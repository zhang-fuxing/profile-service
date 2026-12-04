package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.entity.AuditLog;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.enums.AuditAction;
import com.zhangfuxing.profileservice.filetransfer.enums.ChunkCrcMode;
import com.zhangfuxing.profileservice.filetransfer.enums.CompleteHashMode;
import com.zhangfuxing.profileservice.filetransfer.enums.OverwritePolicy;
import com.zhangfuxing.profileservice.filetransfer.entity.UploadChunk;
import com.zhangfuxing.profileservice.filetransfer.repository.UploadChunkRepository;
import com.zhangfuxing.profileservice.filetransfer.entity.UploadSession;
import com.zhangfuxing.profileservice.filetransfer.repository.UploadSessionRepository;
import com.zhangfuxing.profileservice.filetransfer.dto.ChunkResult;
import com.zhangfuxing.profileservice.filetransfer.dto.HugeInitResult;
import com.zhangfuxing.profileservice.filetransfer.dto.HugeStatus;
import com.zhangfuxing.profileservice.filetransfer.dto.ResumeItem;
import com.zhangfuxing.profileservice.filetransfer.dto.ResumeQueryRequest;
import com.zhangfuxing.profileservice.filetransfer.dto.UploadedFile;
import com.zhangfuxing.profileservice.filetransfer.web.AuthContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.CRC32;

/**
 * 超大文件分片上传。
 *
 * <p>几百 GB 不能走单请求：断网即全部作废、需要双倍磁盘、单请求时长顶不住代理超时。
 * 这里的做法是「预分配 + 定位写」：初始化时在目标目录下建好 {@code .xxx.uploading} 并
 * 预置到最终大小，每个分片用 {@link FileChannel#write(ByteBuffer, long)} 直接写入偏移位置。</p>
 *
 * <p>这样带来三个好处：</p>
 * <ul>
 *   <li>分片可以乱序、可以重传、可以并发，不需要合并阶段；</li>
 *   <li>磁盘只占 1 份空间，不会像「先落分片再合并」那样翻倍；</li>
 *   <li>完成后是同目录 rename，原子生效，不会出现半截文件。</li>
 * </ul>
 */
@Slf4j
@Service
public class HugeFileStorage {

    private static final int COPY_BUFFER = 1024 * 1024;

    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** complete 回执保留多久：客户端的重试窗口是秒级，30 分钟已经远超实际需要 */
    private static final Duration RECEIPT_TTL = Duration.ofMinutes(30);

    /** complete 回执条数上限，防止一次批量上传把内存当缓存用 */
    private static final int RECEIPT_MAX = 2048;

    private final Map<String, CompletedReceipt> receipts = new ConcurrentHashMap<>();

    private final StorageRegistry registry;
    private final PathGuard pathGuard;
    private final PathLocks locks;
    private final TargetResolver targets;
    private final UploadSessionRepository sessions;
    private final UploadChunkRepository chunks;
    private final FileRecordService fileRecords;
    private final FileStorageProperties properties;
    private final DiskGuard diskGuard;
    private final QuotaService quotaService;
    private final OwnerContext ownerContext;
    private final AuditService auditService;
    private final HashBackfillService hashBackfill;
    private final Tika tika = new Tika();

    public HugeFileStorage(StorageRegistry registry,
                           PathGuard pathGuard,
                           PathLocks locks,
                           TargetResolver targets,
                           UploadSessionRepository sessions,
                           UploadChunkRepository chunks,
                           FileRecordService fileRecords,
                           FileStorageProperties properties,
                           DiskGuard diskGuard,
                           QuotaService quotaService,
                           OwnerContext ownerContext,
                           AuditService auditService,
                           HashBackfillService hashBackfill) {
        this.registry = registry;
        this.pathGuard = pathGuard;
        this.locks = locks;
        this.targets = targets;
        this.sessions = sessions;
        this.chunks = chunks;
        this.fileRecords = fileRecords;
        this.properties = properties;
        this.diskGuard = diskGuard;
        this.quotaService = quotaService;
        this.ownerContext = ownerContext;
        this.auditService = auditService;
        this.hashBackfill = hashBackfill;
    }

    // ------------------------------------------------------------------ 初始化

    /**
     * 创建（或复用）一个分片上传会话。
     *
     * <p>整体一个事务：续传时要先判断断点文件是否还在，不在就地把旧会话作废再建新的（见
     * {@link #discardBroken}），这两步必须在同一个事务里，否则会出现「旧会话没了、新会话没建」的空窗。</p>
     *
     * @param resume   为 true 时，若同一目标路径存在未完成且大小一致的会话，直接返回它，实现断点续传
     * @param maxSpeed 客户端申请的单任务限速（字节/秒），0 或 null 表示不限；续传可重新指定
     */
    @Transactional
    public HugeInitResult init(String rootId, String relPath, long totalSize,
                               Integer requestedChunkSize, OverwritePolicy policy, boolean resume, Long maxSpeed) {
        StorageRegistry.RootEntry root = registry.require(rootId);
        String normalized = PathGuard.normalizeRelative(relPath);
        if (normalized.isEmpty()) {
            throw new BizException(40005, "目标路径为空");
        }
        Path target = pathGuard.resolve(rootId, normalized);
        String fileName = target.getFileName().toString();
        if (!root.accept(fileName)) {
            throw new BizException(40006, "目录[" + root.name() + "]不允许上传该类型文件: " + fileName);
        }
        if (totalSize <= 0) {
            throw new BizException(40015, "文件大小必须大于 0");
        }
        long maxTotal = properties.getHuge().getMaxTotalSize();
        if (maxTotal > 0 && totalSize > maxTotal) {
            throw new BizException(41304, "文件超过允许的大小上限 " + human(maxTotal));
        }
        int chunkSize = normalizeChunkSize(requestedChunkSize);
        int chunkCount = (int) ((totalSize + chunkSize - 1) / chunkSize);

        String pathHash = FileRecordService.pathHash(rootId, normalized);
        if (resume) {
            Optional<UploadSession> exist = sessions
                    .findFirstByRootIdAndPathHashAndStatusOrderByIdDesc(
                            rootId, pathHash, UploadSession.STATUS_UPLOADING);
            if (exist.isEmpty()) {
                // 老数据兜底：改 pathHash 口径之前建的会话按改名后的落点存哈希，
                // 用请求名查不到。用户的几十 GB 断点就在这类会话里，不能让他从头重传。
                exist = findSessionByOriginalName(rootId, normalized, totalSize);
            }
            if (exist.isPresent() && exist.get().getTotalSize() == totalSize) {
                UploadSession reused = exist.get();
                if (!tempIntact(reused)) {
                    // 断点文件已经不在了（手工清理、换机器、临时目录被扫掉），这条会话再也传不动：
                    // 立刻作废，让下面按新会话重新建一遍。否则客户端拿到的还是旧 uploadId，
                    // 第一片就撞 40907「文件已丢失，请重新初始化」，用户得自己去会话页手动移除
                    discardBroken(reused);
                } else {
                    if (maxSpeed != null && maxSpeed > 0 && !maxSpeed.equals(reused.getMaxSpeed())) {
                        reused.setMaxSpeed(maxSpeed);
                        sessions.save(reused);
                    }
                    log.info("复用未完成会话 {} -> {}", reused.getUploadId(), normalized);
                    return toInitResult(reused, true, false);
                }
            }
        }

        Path parent = target.getParent();
        return locks.withLock(parent, () -> {
            try {
                Files.createDirectories(parent);
                SafeWrite.assertNoSymlink(root.realPath(), parent);

                // 空间先算清楚：几百 GB 的预分配如果不提前拦，写到一半磁盘满会更难受
                diskGuard.assertWritable(parent, totalSize);
                // 配额同理，必须在 setLength 之前——预分配失败会留下半截文件，比直接拒更麻烦
                quotaService.assertFits(totalSize);

                Path finalTarget = targets.resolve(target, policy);
                if (finalTarget == null) {
                    // 策略是跳过且目标已存在：连会话都不建，直接告诉客户端这个文件已经好了
                    return HugeInitResult.done(rootId,
                            fileRecords.skipped(rootId, normalized, fileName),
                            HugeInitResult.SKIP_EXISTING);
                }

                String uploadId = UUID.randomUUID().toString().replace("-", "");
                String tempName = "." + finalTarget.getFileName() + "." + uploadId.substring(0, 8) + ".uploading";
                Path temp = finalTarget.getParent().resolve(tempName);
                preallocate(temp, totalSize);

                String finalRel = root.realPath().relativize(finalTarget).toString().replace('\\', '/');
                UploadSession session = new UploadSession();
                session.setUploadId(uploadId);
                session.setRootId(rootId);
                session.setRelPath(finalRel);
                // pathHash 必须存「客户端请求的路径」，不能存改名后的 finalRel：
                // 目标已存在时 RENAME 会把 a.iso 落成 a(1).iso，客户端的下一次 init 仍然发 a.iso，
                // 若按 finalRel 存哈希，续传查询永远查不到这条会话——取消后重传就会从 0 重来、
                // 而且每重试一次就多出一个 a(2)、a(3)。展示用的落点由 relPath 负责。
                session.setPathHash(pathHash);
                session.setFileName(finalTarget.getFileName().toString());
                session.setTotalSize(totalSize);
                session.setChunkSize(chunkSize);
                session.setChunkCount(chunkCount);
                session.setUploadedCount(0);
                session.setTempName(tempName);
                session.setStatus(UploadSession.STATUS_UPLOADING);
                session.setMaxSpeed(maxSpeed != null && maxSpeed > 0 ? maxSpeed : null);
                OwnerContext.Owner owner = ownerContext.current();
                session.setClientIp(owner.ip());
                session.setOwnerSubject(owner.subject());
                session.setCreateTime(LocalDateTime.now());
                session.setUpdateTime(LocalDateTime.now());
                sessions.save(session);

                log.info("创建分片会话 {} -> {} ({} 片 x {})",
                        uploadId, finalRel, chunkCount, human(chunkSize));
                return toInitResult(session, false, false);
            } catch (IOException e) {
                throw new BizException(50009, "初始化分片会话失败: " + e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------ 单片直传

    /**
     * 单片直传：一次请求内跑完「预分配 → 写入 → 原子改名 → 登记」，不建会话。
     *
     * <p>这是分片协议的 1 片特例，不是另一套落盘实现——预分配、定位写入、改名、
     * 哈希计算都与分片路径共用同一批方法。给几 KB 到几百 MB 的文件用：省掉 init 与
     * complete 两次往返，但代价是没有断点续传，传输中断就得重来，所以超过阈值必须走分片。</p>
     *
     * <p>哈希在这里边写边算（{@link java.security.DigestInputStream}），不再回读一遍盘，
     * 因此写出来的记录天然可信，可以直接当秒传源——这一点与分片路径不同：分片要么
     * {@code complete} 带了 sha256，要么命中 {@code huge.hash-on-complete} 的补算策略，
     * 记录才会变成「已校验」。</p>
     *
     * @param declaredLength 客户端声明的字节数，来自 Content-Length，必须准确
     */
    public UploadedFile oneShot(String rootId, String relPath, InputStream in, long declaredLength,
                                OverwritePolicy policy) {
        StorageRegistry.RootEntry root = registry.require(rootId);
        String normalized = PathGuard.normalizeRelative(relPath);
        if (normalized.isEmpty()) {
            throw new BizException(40005, "目标路径为空");
        }
        Path target = pathGuard.resolve(rootId, normalized);
        String fileName = target.getFileName().toString();
        if (!root.accept(fileName)) {
            throw new BizException(40006, "目录[" + root.name() + "]不允许上传该类型文件: " + fileName);
        }
        if (declaredLength <= 0) {
            throw new BizException(40015, "文件大小必须大于 0");
        }
        long limit = properties.getMaxFileSize();
        if (declaredLength > limit) {
            throw new BizException(41301, "文件超过单片直传上限 " + human(limit) + "，请改用分片上传: " + normalized);
        }

        Path parent = target.getParent();
        // 水位与配额都在落盘前判断：满了就别浪费带宽收数据
        diskGuard.assertWritable(parent, declaredLength);
        if (Files.exists(target)) {
            if (policy == OverwritePolicy.SKIP) {
                return fileRecords.skipped(rootId, normalized, fileName);
            }
            if (policy == OverwritePolicy.FAIL) {
                throw new BizException(40901, "目标文件已存在: " + normalized);
            }
        }

        String tempName = "." + fileName + "." + UUID.randomUUID().toString().replace("-", "")
                .substring(0, 8) + ".uploading";
        Path temp = parent.resolve(tempName);
        String sha256;
        try {
            Files.createDirectories(parent);
            SafeWrite.assertNoSymlink(root.realPath(), parent);
            preallocate(temp, declaredLength);

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (DigestInputStream din = new DigestInputStream(in, digest)) {
                WriteResult written = writeAt(temp, 0, din, declaredLength);
                if (written.written() != declaredLength) {
                    throw new BizException(40018, "内容不足，期望 " + declaredLength
                            + " 字节，实际 " + written.written() + " 字节");
                }
            }
            sha256 = HexFormat.of().formatHex(digest.digest());
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new BizException(50009, "单片直传写入失败: " + e.getMessage());
        } catch (NoSuchAlgorithmException e) {
            deleteQuietly(temp);
            throw new BizException(50002, "SHA-256 不可用");
        } catch (RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }

        return locks.withLock(parent, () -> {
            Path finalTarget = targets.resolve(target, policy);
            if (finalTarget == null) {
                deleteQuietly(temp);
                return fileRecords.skipped(rootId, normalized, fileName);
            }
            try {
                Path finalParent = finalTarget.getParent();
                SafeWrite.assertNoSymlink(root.realPath(), finalParent);
                Files.createDirectories(finalParent);
                SafeWrite.moveAtomically(temp, finalTarget);
            } catch (IOException e) {
                deleteQuietly(temp);
                throw new BizException(50004, "落盘失败: " + e.getMessage());
            }
            String rel = root.realPath().relativize(finalTarget).toString().replace('\\', '/');
            String mime = detectMime(finalTarget, finalTarget.getFileName().toString());
            return fileRecords.register(rootId, rel, finalTarget.getFileName().toString(),
                    declaredLength, sha256, true, mime, "ONE");
        });
    }

    // ------------------------------------------------------------------ 分片写入

    /**
     * 写入一个分片，并按 {@code huge.chunk-crc} 的策略决定校验的严格程度。
     *
     * @param crc32Hex 客户端给的分片 CRC32（十六进制），没有则传 null
     */
    public ChunkResult writeChunk(String uploadId, int chunkIndex, InputStream in,
                                  long contentLength, String crc32Hex) {
        UploadSession session = requireActive(uploadId);
        if (chunkIndex < 0 || chunkIndex >= session.getChunkCount()) {
            throw new BizException(40016, "分片序号越界: " + chunkIndex);
        }
        long expected = expectedSize(session, chunkIndex);
        if (contentLength >= 0 && contentLength != expected) {
            throw new BizException(40017,
                    "分片大小不符，期望 " + expected + " 字节，实际 " + contentLength + " 字节");
        }

        Path temp = resolveTempFile(session);
        if (!Files.isRegularFile(temp)) {
            throw new BizException(40907, "上传中的文件已丢失，请重新初始化: " + uploadId);
        }
        // 每次写入前过一眼水位（结果有缓存，不贵），避免真把卷写满
        diskGuard.assertWritable(temp.getParent(), 0);

        ChunkCrcMode mode = properties.getHuge().getChunkCrc();
        String declared = StringUtils.hasText(crc32Hex) ? crc32Hex.trim() : null;
        if (mode == ChunkCrcMode.ENFORCE && declared == null) {
            throw new BizException(40023, "当前要求分片必须携带 CRC32（请求头 X-Chunk-Crc32）");
        }

        WriteResult result = writeAt(temp, (long) chunkIndex * session.getChunkSize(), in, expected);
        if (result.written() != expected) {
            throw new BizException(40018,
                    "分片内容不足，期望 " + expected + " 字节，实际 " + result.written() + " 字节");
        }

        // 校验放在写完之后：数据已经落位，warn 模式可以照常接受，只是留一条痕迹
        if (declared != null && !declared.equalsIgnoreCase(result.crc32Hex())) {
            String message = "分片 CRC32 不一致：声明 " + declared + "，实际 " + result.crc32Hex();
            if (mode == ChunkCrcMode.ENFORCE) {
                throw new BizException(40014, message + "（已拒绝，请重传该分片）");
            }
            log.warn("[{}#{}] {}", uploadId, chunkIndex, message);
            auditCrcMismatch(uploadId, chunkIndex, message);
        }

        boolean fresh = !chunks.existsByUploadIdAndChunkIndex(uploadId, chunkIndex);
        if (fresh) {
            UploadChunk chunk = new UploadChunk();
            chunk.setUploadId(uploadId);
            chunk.setChunkIndex(chunkIndex);
            chunk.setChunkSize(result.written());
            // 存实际算出来的值：客户端没给也能事后核对，给了不一致时更能看出差异
            chunk.setCrc32(result.crc32Hex());
            chunk.setCreateTime(LocalDateTime.now());
            try {
                chunks.save(chunk);
                session.setUploadedCount(session.getUploadedCount() + 1);
            } catch (Exception e) {
                // 并发重传同一片时唯一约束会冲突，忽略即可，数据已经写进文件
                log.debug("分片记录已存在: {}#{}", uploadId, chunkIndex);
            }
        }
        session.setUpdateTime(LocalDateTime.now());
        sessions.save(session);

        return new ChunkResult(uploadId, chunkIndex, session.getUploadedCount(), session.getChunkCount());
    }

    /** warn 模式下的不一致要留痕，否则"只警告"等于没警告 */
    private void auditCrcMismatch(String uploadId, int chunkIndex, String message) {
        try {
            AuditLog auditLog = new AuditLog();
            auditLog.setPrincipal(AuthContext.current().name());
            auditLog.setAuthMode(AuthContext.current().mode());
            auditLog.setClientIp(ownerContext.current().ip());
            auditLog.setHttpMethod("PUT");
            auditLog.setUri("/api/v1/upload/huge/" + uploadId + "/chunk/" + chunkIndex);
            auditLog.setAction(AuditAction.UPLOAD_CRC_MISMATCH.name());
            auditLog.setSuccess(1);
            auditLog.setHttpStatus(200);
            auditLog.setMessage(message);
            auditLog.setCostMs(0L);
            auditLog.setCreateTime(LocalDateTime.now());
            auditService.record(auditLog);
        } catch (Exception e) {
            log.debug("CRC 告警审计写入失败: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 查询与收尾

    /** 轻量取会话，只读元数据，不查分片表；分片接口每片都要用，不能带重查询 */
    public UploadSession sessionOf(String uploadId) {
        return sessions.findByUploadId(uploadId).orElse(null);
    }

    /**
     * 查会话进度，客户端续传前用它确认还差哪几片。
     *
     * <p>这里也校验状态：只有一个合法状态，会话行不在或状态异常都按「不存在」处理。
     * 否则客户端会拿到一份看着能续的位图，往下一片才被拒，多一次无谓往返。</p>
     *
     * @param uploadId 会话 id
     * @return 进度
     */
    public HugeStatus status(String uploadId) {
        UploadSession session = sessions.findByUploadId(uploadId)
                .orElseThrow(() -> new BizException(40402,
                        "上传会话不存在（可能已完成或已被清理）: " + uploadId));
        if (session.getStatus() != null && session.getStatus() != UploadSession.STATUS_UPLOADING) {
            throw new BizException(40402,
                    "上传会话不存在（可能已完成或已被清理）: " + uploadId);
        }
        return new HugeStatus(session.getUploadId(), session.getRootId(), session.getRelPath(),
                session.getFileName(), session.getTotalSize(), session.getChunkSize(),
                session.getChunkCount(), session.getUploadedCount(), uploadedIndexes(uploadId),
                statusName(session.getStatus()), TS.format(session.getCreateTime()),
                TS.format(session.getUpdateTime()));
    }

    /**
     * 批量断点查询：客户端把整个目录的清单报上来，一次拿回每个文件的状态。
     *
     * <p>目录同步场景靠它决定「跳过整个文件 / 从第几片接着传 / 从头开始」，
     * 比逐个文件调 init 要省一个数量级的请求。</p>
     */
    public List<ResumeItem> statusBatch(String rootId, List<ResumeQueryRequest.Item> items) {
        registry.require(rootId);
        List<ResumeItem> result = new ArrayList<>(items.size());
        for (ResumeQueryRequest.Item item : items) {
            try {
                String normalized = PathGuard.normalizeRelative(item.getRelPath());
                Optional<FileRecord> done = fileRecords.findByPath(rootId, normalized);
                if (done.isPresent() && done.get().getStatus() == 0
                        && done.get().getFileSize() == item.getSize()) {
                    result.add(new ResumeItem(normalized, item.getSize(), "DONE", null,
                            0, 0, 0, List.of(), done.get().getFileId()));
                    continue;
                }
                String pathHash = FileRecordService.pathHash(rootId, normalized);
                Optional<UploadSession> active = sessions
                        .findFirstByRootIdAndPathHashAndStatusOrderByIdDesc(
                                rootId, pathHash, UploadSession.STATUS_UPLOADING);
                if (active.isPresent() && active.get().getTotalSize() == item.getSize()) {
                    UploadSession session = active.get();
                    result.add(new ResumeItem(normalized, item.getSize(), "UPLOADING",
                            session.getUploadId(), session.getChunkSize(), session.getChunkCount(),
                            session.getUploadedCount(), uploadedIndexes(session.getUploadId()), null));
                } else {
                    result.add(new ResumeItem(normalized, item.getSize(), "NONE", null,
                            0, 0, 0, List.of(), null));
                }
            } catch (Exception e) {
                log.warn("断点查询失败 [{}]: {}", item.getRelPath(), e.getMessage());
                result.add(new ResumeItem(item.getRelPath(), item.getSize(), "NONE", null,
                        0, 0, 0, List.of(), null));
            }
        }
        return result;
    }

    public List<Integer> uploadedIndexes(String uploadId) {
        List<Integer> indexes = new ArrayList<>();
        for (UploadChunk chunk : chunks.findByUploadIdOrderByChunkIndexAsc(uploadId)) {
            indexes.add(chunk.getChunkIndex());
        }
        return indexes;
    }

    /**
     * 校验完整性并原子改名落定。
     *
     * <p>哈希有三条路，由 {@code file.storage.huge.hash-on-complete} 决定，三条路的
     * 记录口径完全一致（{@code sha256_verified=1} 才能当秒传源）：</p>
     * <ul>
     *   <li>客户端传了 {@code sha256}：这里读盘算一遍并比对，不一致直接拒（{@code 40906}）；</li>
     *   <li>没传、配置为 {@code sync}：在返回前算完，调用方拿到的记录当场可当秒传源；</li>
     *   <li>没传、配置为 {@code async}：落盘后丢给后台补算，这次返回的哈希仍是空——
     *       客户端如果要立刻秒传同一个内容，自己带 {@code sha256} 更划算；</li>
     *   <li>没传、配置为 {@code off} 或超过 {@code hash-on-complete-max-size}：不补，
     *       该记录永远不可信，只能用管理端重算。</li>
     * </ul>
     *
     * @param sha256 客户端给出的整文件哈希，为空则按上面的补算策略处理
     */
    public UploadedFile complete(String uploadId, String sha256) {
        // 幂等：客户端没收到响应会重试 complete，这时不该报「会话不存在」。
        // 成功那一刻会话行就删掉了，所以重试走回执；回执只在内存里活 30 分钟，
        // 跨实例或进程重启后退化成 40402——这是删掉「已完成」状态的代价，也是它的边界。
        UploadedFile replay = replayCompleted(uploadId);
        if (replay != null) {
            log.info("complete 重放命中回执 {} -> {}", uploadId, replay.getRelPath());
            return replay;
        }
        UploadSession session = sessions.findByUploadId(uploadId)
                .orElseThrow(() -> new BizException(40402,
                        "上传会话不存在（可能已完成或已被清理）: " + uploadId));
        session = requireActive(uploadId);
        long uploaded = chunks.countByUploadId(uploadId);
        if (uploaded != session.getChunkCount()) {
            throw new BizException(40903,
                    "分片不完整，已上传 " + uploaded + "/" + session.getChunkCount());
        }
        Path temp = resolveTempFile(session);
        if (!Files.isRegularFile(temp)) {
            throw new BizException(40907, "上传中的文件已丢失: " + uploadId);
        }
        try {
            long size = Files.size(temp);
            if (size != session.getTotalSize()) {
                throw new BizException(40905, "文件大小不符，期望 "
                        + session.getTotalSize() + " 字节，实际 " + size + " 字节");
            }
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            String verifiedSha = null;
            boolean backfill = false;
            if (StringUtils.hasText(sha256)) {
                if (!properties.getHuge().isAllowSha256Verify()) {
                    throw new BizException(40019, "服务端已关闭整文件哈希校验");
                }
                verifiedSha = sha256Of(temp);
                if (!verifiedSha.equalsIgnoreCase(sha256.trim())) {
                    throw new BizException(40906, "整文件 SHA-256 校验失败，请重传");
                }
            } else {
                CompleteHashMode mode = completeHashMode(size);
                if (mode == CompleteHashMode.SYNC) {
                    verifiedSha = sha256Of(temp);
                } else if (mode == CompleteHashMode.ASYNC) {
                    backfill = true;
                }
            }

            StorageRegistry.RootEntry root = registry.require(session.getRootId());
            Path target = pathGuard.resolve(session.getRootId(), session.getRelPath());
            Path parent = target.getParent();
            SafeWrite.assertNoSymlink(root.realPath(), parent);
            Files.createDirectories(parent);
            SafeWrite.moveAtomically(temp, target);

            String rel = root.realPath().relativize(target).toString().replace('\\', '/');
            String mime = detectMime(target, session.getFileName());
            UploadedFile uploadedFile = fileRecords.register(session.getRootId(), rel,
                    session.getFileName(), size, verifiedSha, verifiedSha != null, mime, "HUGE");

            // 传完即删行：这条会话的使命结束了。留一行「已完成」没有读取方，
            // 却会让管理页上真正在传的会话被历史记录挤下去。
            sessions.delete(session);
            // 完成后清掉分片明细，避免表随上传次数无限膨胀
            chunks.deleteByUploadId(uploadId);

            if (backfill) {
                // 异步补算：这里只入队，不读盘。提交时刻用来识别「补算期间同路径被重新写过」
                hashBackfill.submit(uploadedFile.getFileId(), session.getRootId(), rel, size, LocalDateTime.now());
            }

            // 回执留在内存里，供客户端重试 complete 时拿回同一份结果
            rememberCompleted(uploadId, uploadedFile);

            log.info("分片上传完成 {} -> {} ({}{})", uploadId, rel, human(size),
                    verifiedSha != null ? "，哈希已算" : backfill ? "，哈希后台补算" : "");
            return uploadedFile;
        } catch (IOException e) {
            throw new BizException(50010, "合并落盘失败: " + e.getMessage());
        }
    }

    /**
     * complete 的回执：{@code uploadId → 完成结果}，只活在内存里。
     *
     * @param file     已落定的文件
     * @param happened 完成时刻，用来淘汰过期回执
     */
    private record CompletedReceipt(UploadedFile file, LocalDateTime happened) {
    }

    /**
     * 取出重放结果。
     *
     * @param uploadId 会话 id
     * @return 之前那次 complete 的结果；没命中或已过期返回 null
     */
    private UploadedFile replayCompleted(String uploadId) {
        CompletedReceipt receipt = receipts.get(uploadId);
        if (receipt == null) {
            return null;
        }
        if (receipt.happened().isBefore(LocalDateTime.now().minus(RECEIPT_TTL))) {
            receipts.remove(uploadId);
            return null;
        }
        return receipt.file();
    }

    /**
     * 记一条回执，顺手把过期的和超量的清掉。
     *
     * <p>为什么用内存而不是留一行「已完成」会话：会话行的作用是断点续传，完成之后它
     * 什么也不承载，只为幂等留着一行等于把历史堆进业务表。回执的语义本来就是
     * 「刚才那次请求的结果」，放进程里更贴合，代价是重启/跨实例后退化成 40402。</p>
     *
     * @param uploadId 会话 id
     * @param file     完成结果
     */
    private void rememberCompleted(String uploadId, UploadedFile file) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime deadline = now.minus(RECEIPT_TTL);
        receipts.entrySet().removeIf(entry -> entry.getValue().happened().isBefore(deadline));
        if (receipts.size() >= RECEIPT_MAX) {
            // 半小时内完成了几千个（批量小文件）：按时间淘汰一半，保住最近的那批
            receipts.entrySet().stream()
                    .sorted(Comparator.comparing(entry -> entry.getValue().happened()))
                    .limit(receipts.size() / 2L)
                    .map(Map.Entry::getKey)
                    .toList()
                    .forEach(receipts::remove);
        }
        receipts.put(uploadId, new CompletedReceipt(file, now));
    }

    /**
     * 客户端主动放弃一次上传：删临时文件、删分片行，最后把会话行也删掉。
     *
     * <p>顺序是先删文件再删行：行一旦消失，客户端再发分片就是 40402，
     * 这时临时文件必须已经不在，否则会留下没人认领的 {@code .uploading}。</p>
     *
     * @param uploadId 会话 id
     */
    public void cancel(String uploadId) {
        UploadSession session = sessions.findByUploadId(uploadId)
                .orElseThrow(() -> new BizException(40402, "上传会话不存在: " + uploadId));
        if (session.getStatus() != null && session.getStatus() != UploadSession.STATUS_UPLOADING) {
            // 老库里可能还躺着非上传中的行，它们没有临时文件可删
            sessions.delete(session);
            return;
        }
        deleteTempQuietly(session);
        chunks.deleteByUploadId(uploadId);
        sessions.delete(session);
    }

    /**
     * 每小时回收一次废弃会话。
     *
     * <p>判据是「空闲」而不是「总时长」：分片写入会刷新 update_time，正在传的会话永远不会被这里碰到。
     * 所以传 3 天还是 30 小时都不会被误杀，只有真的停下来超过窗口才会被回收。</p>
     *
     * <p>回收是条件删除（{@code deleteByIdAndStatusAndUpdateTimeBefore}）：只有「此刻仍然空闲」的行
     * 才会被删。这样清理任务和写入线程之间不需要锁——谁先到谁说了算，删不到说明有人在传。</p>
     */
    @Scheduled(fixedDelay = 3600_000L, initialDelay = 300_000L)
    @Transactional
    public void cleanupExpired() {
        LocalDateTime now = LocalDateTime.now();
        int idleHours = properties.getHuge().getSessionIdleHours();
        int emptyHours = properties.getHuge().getSessionEmptyHours();
        // 先用较短的窗口捞候选，再按各自窗口精确判断
        LocalDateTime candidateDeadline = now.minusHours(Math.min(idleHours, emptyHours));
        List<UploadSession> candidates = sessions.findByStatusAndUpdateTimeBefore(
                UploadSession.STATUS_UPLOADING, candidateDeadline);

        int reclaimed = 0;
        for (UploadSession session : candidates) {
            boolean neverUploaded = session.getUploadedCount() == null || session.getUploadedCount() == 0;
            LocalDateTime deadline = now.minusHours(neverUploaded ? emptyHours : idleHours);
            int claimed = sessions.deleteByIdAndStatusAndUpdateTimeBefore(session.getId(),
                    UploadSession.STATUS_UPLOADING, deadline);
            if (claimed == 0) {
                continue;
            }
            log.info("回收{}会话 {} -> {}", neverUploaded ? "空" : "空闲",
                    session.getUploadId(), session.getRelPath());
            deleteTempQuietly(session);
            chunks.deleteByUploadId(session.getUploadId());
            reclaimed++;
        }
        if (reclaimed > 0) {
            log.info("回收废弃会话 {} 个（空闲 {} 小时 / 空会话 {} 小时）", reclaimed, idleHours, emptyHours);
        }
        // 顺手清掉老版本留下的「已完成 / 已取消 / 已过期」行
        int legacy = sessions.deleteByStatusNot(UploadSession.STATUS_UPLOADING);
        if (legacy > 0) {
            log.info("清理历史会话状态行 {} 个", legacy);
        }
    }

    /**
     * 每天扫一次孤儿临时文件。
     *
     * <p>会话过期时文件可能正被占用（Windows 上删不掉），于是留下一个已经没有任何会话认领的
     * {@code .uploading}；进程崩溃也会留同样的东西。这类文件只能扫盘回收，否则会一直占着等于整个文件大小的空间。</p>
     */
    @Scheduled(cron = "0 15 3 * * ?")
    public void sweepOrphanTempFiles() {
        Set<String> active = new HashSet<>(sessions.findTempNamesByStatus(UploadSession.STATUS_UPLOADING));
        // 判据以「库里有没有这条会话」为准（active），这个窗口只防「文件刚建、会话行还没提交」。
        // 单实例或多实例共用一个库时两小时足够；各连各的库又共用文件根目录（开发环境）时，
        // 对方的会话在这里查不到，必须把 orphan-grace-hours 调大。
        int graceHours = properties.getHuge().getOrphanGraceHours() > 0
                ? properties.getHuge().getOrphanGraceHours()
                : properties.getHuge().getSessionEmptyHours();
        LocalDateTime cutoff = LocalDateTime.now().minusHours(graceHours);
        FileTime cutoffTime = FileTime.from(cutoff.atZone(ZoneId.systemDefault()).toInstant());
        int deleted = 0;

        for (StorageRegistry.RootEntry root : registry.all()) {
            try (Stream<Path> paths = Files.walk(root.realPath(), properties.getMaxDepth() + 2)) {
                for (Path path : paths.toList()) {
                    String name = path.getFileName() == null ? "" : path.getFileName().toString();
                    if (!name.endsWith(".uploading") || active.contains(name)) {
                        continue;
                    }
                    try {
                        if (Files.getLastModifiedTime(path).compareTo(cutoffTime) > 0) {
                            continue;
                        }
                        Files.delete(path);
                        deleted++;
                        log.info("清理孤儿临时文件 {}", path);
                    } catch (IOException e) {
                        log.warn("清理孤儿临时文件失败 {}: {}", path, e.getMessage());
                    }
                }
            } catch (IOException e) {
                log.warn("扫描孤儿临时文件失败 {}: {}", root.realPath(), e.getMessage());
            }
        }
        if (deleted > 0) {
            log.info("孤儿临时文件清理完成，共 {} 个", deleted);
        }
    }

    // ------------------------------------------------------------------ 内部实现

    private int normalizeChunkSize(Integer requested) {
        FileStorageProperties.Huge cfg = properties.getHuge();
        if (requested == null || requested <= 0) {
            return cfg.getChunkSize();
        }
        return Math.max(cfg.getMinChunkSize(), Math.min(cfg.getMaxChunkSize(), requested));
    }

    private long expectedSize(UploadSession session, int index) {
        if (index == session.getChunkCount() - 1) {
            return session.getTotalSize() - (long) session.getChunkSize() * index;
        }
        return session.getChunkSize();
    }

    /**
     * 断点文件是否还在、大小是否仍是当初预分配的那个。
     *
     * <p>光判存在不够：文件被截断（手工复制、磁盘故障、第三方清理工具）之后写到最后一片才发现
     * 空洞，前面几百 GB 白传。大小对不上就当它坏了，重新初始化。</p>
     *
     * @param session 会话
     * @return 可继续续传时为 true
     */
    private boolean tempIntact(UploadSession session) {
        try {
            Path temp = resolveTempFile(session);
            return Files.isRegularFile(temp) && Files.size(temp) == session.getTotalSize();
        } catch (RuntimeException | IOException e) {
            log.debug("检查断点文件失败 {}: {}", session.getTempName(), e.getMessage());
            return false;
        }
    }

    /**
     * 兜底查会话：请求路径查不到时，按「文件名只差一个 (n) 后缀」再找一遍。
     *
     * <p>为什么需要：目标已存在时 RENAME 会把 {@code a.iso} 落成 {@code a(1).iso}，而早期版本把这个
     * 落点的哈希写进了 {@code path_hash}。客户端下一次 init 发的还是 {@code a.iso}，按哈希永远查不到，
     * 于是每点一次「重传」就新建一条会话、从 0 开始，还顺带多出一个 {@code a(2).iso}。
     * 新会话已改成存请求路径的哈希，这一条只为救存量断点（几十 GB 重传代价太大）。</p>
     *
     * @param rootId    根目录 id
     * @param normalized 客户端请求的相对路径
     * @param totalSize  申报的文件大小
     * @return 命中的未完成会话，没有则为空
     */
    private Optional<UploadSession> findSessionByOriginalName(String rootId, String normalized, long totalSize) {
        String name = normalized.substring(normalized.lastIndexOf('/') + 1);
        for (UploadSession s : sessions.findTop2000ByStatusOrderByUpdateTimeAsc(UploadSession.STATUS_UPLOADING)) {
            if (!rootId.equals(s.getRootId()) || s.getTotalSize() != totalSize || !tempIntact(s)) {
                continue;
            }
            if (name.equals(s.getFileName()) || name.equals(stripRenameSuffix(s.getFileName()))) {
                log.info("按原文件名命中改名后的断点会话 {} -> {}", s.getUploadId(), s.getRelPath());
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    /**
     * 去掉 RENAME 追加的序号：{@code a(1).iso -> a.iso}。
     *
     * @param fileName 落点文件名
     * @return 去掉序号后的名字；不是「名字(数字).扩展名」的形状则原样返回
     */
    private static String stripRenameSuffix(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        if (!base.endsWith(")")) {
            return fileName;
        }
        int open = base.lastIndexOf('(');
        if (open <= 0 || open >= base.length() - 2) {
            return fileName;
        }
        for (int i = open + 1; i < base.length() - 1; i++) {
            if (!Character.isDigit(base.charAt(i))) {
                return fileName;
            }
        }
        return base.substring(0, open) + ext;
    }

    /**
     * 作废一条已经传不动的会话（断点文件丢失或被截断）。
     *
     * <p>顺序和取消一致：先抢着删行再删文件。删不到说明客户端刚好在写，那就让它继续，
     * 下一次 init 再判一次。这里不抛异常——调用方接下来会按新会话初始化。</p>
     *
     * @param session 会话
     */
    private void discardBroken(UploadSession session) {
        int claimed = sessions.deleteByUploadIdAndStatus(session.getUploadId(),
                UploadSession.STATUS_UPLOADING);
        if (claimed == 0) {
            return;
        }
        deleteTempQuietly(session);
        chunks.deleteByUploadId(session.getUploadId());
        log.warn("作废失效会话 {} -> {}（断点文件已丢失或大小不符），按新会话重新初始化",
                session.getUploadId(), session.getRelPath());
    }

    private void preallocate(Path temp, long totalSize) throws IOException {
        // RandomAccessFile.setLength 在 NTFS 与 ext4 上都是扩展长度而非逐字节零填充，几百 GB 也是秒级
        try (RandomAccessFile raf = new RandomAccessFile(temp.toFile(), "rw")) {
            raf.setLength(totalSize);
        }
    }

    /**
     * 定位写入分片内容，同时算出这一片的 CRC32。
     *
     * <p>校验不放在这里：这里是"写"的职责，是否拒绝由策略决定（见 {@link #writeChunk}）。</p>
     */
    private WriteResult writeAt(Path file, long offset, InputStream in, long expected) {
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[COPY_BUFFER];
        long written = 0;
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                written += read;
                if (written > expected) {
                    throw new BizException(40020, "分片内容超过预期大小 " + expected + " 字节");
                }
                crc.update(buffer, 0, read);
                ByteBuffer bufferView = ByteBuffer.wrap(buffer, 0, read);
                long position = offset + written - read;
                while (bufferView.hasRemaining()) {
                    position += channel.write(bufferView, position);
                }
            }
        } catch (IOException e) {
            throw new BizException(50008, "分片写入失败: " + e.getMessage());
        }
        return new WriteResult(written, Long.toHexString(crc.getValue()));
    }

    /** 写入结果：实数与实算 CRC32（小写十六进制，无前导零） */
    private record WriteResult(long written, String crc32Hex) {
    }

    private String sha256Of(Path file) throws IOException {
        return Hashing.sha256Of(file);
    }

    /**
     * 解析这次 complete 该用哪种哈希策略：配置档位 + 体积上限，超限一律当 {@code OFF}。
     *
     * <p>体积上限放在这里而不是每个调用点各判一次，是为了让「配了什么」和「实际怎么做」
     * 只有一个出口；将来加「按目录单独配」也只需要改这一个方法。</p>
     */
    private CompleteHashMode completeHashMode(long size) {
        CompleteHashMode mode = properties.getHuge().getHashOnComplete();
        if (mode == null || mode == CompleteHashMode.OFF) {
            return CompleteHashMode.OFF;
        }
        DataSize max = properties.getHuge().getHashOnCompleteMaxSize();
        if (max != null && max.toBytes() > 0 && size > max.toBytes()) {
            log.debug("文件 {} 字节超过哈希补算上限 {}，跳过", size, max);
            return CompleteHashMode.OFF;
        }
        return mode;
    }

    /**
     * 取一条仍然有效的会话，分片写入与 complete 的前置检查。
     *
     * <p>会话行被删掉就等于「这次上传结束了」（完成、取消、回收三者同此），
     * 所以统一回 40402，不再区分「已结束」这种状态语义——那张状态表已经没有了。</p>
     *
     * @param uploadId 会话 id
     * @return 会话
     */
    private UploadSession requireActive(String uploadId) {
        UploadSession session = sessions.findByUploadId(uploadId)
                .orElseThrow(() -> new BizException(40402,
                        "上传会话不存在（可能已完成或已被清理）: " + uploadId));
        if (session.getStatus() != null && session.getStatus() != UploadSession.STATUS_UPLOADING) {
            throw new BizException(40402,
                    "上传会话不存在（可能已完成或已被清理）: " + uploadId);
        }
        return session;
    }

    private Path resolveTempFile(UploadSession session) {
        Path target = pathGuard.resolve(session.getRootId(), session.getRelPath());
        return target.getParent().resolve(session.getTempName());
    }

    private void deleteTempQuietly(UploadSession session) {
        try {
            Files.deleteIfExists(resolveTempFile(session));
        } catch (Exception e) {
            log.warn("清理临时文件失败: {} - {}", session.getTempName(), e.getMessage());
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("清理临时文件失败: {} - {}", path, e.getMessage());
        }
    }

    private String detectMime(Path file, String fileName) {
        try (InputStream in = Files.newInputStream(file)) {
            return tika.detect(in, fileName);
        } catch (Exception e) {
            return "application/octet-stream";
        }
    }

    private HugeInitResult toInitResult(UploadSession session, boolean resumed, boolean skipped) {
        return new HugeInitResult(session.getUploadId(), session.getRootId(), session.getRelPath(),
                session.getFileName(), session.getTotalSize(), session.getChunkSize(),
                session.getChunkCount(), uploadedIndexes(session.getUploadId()), skipped, resumed,
                null, null);
    }

    /**
     * 会话状态名，供 {@code huge_status} 响应使用。
     *
     * <p>会话只剩「上传中」一种状态，但字段保留：客户端和 SDK 都在读它，删掉是破坏性变更。
     * 老库里残留的异常值一律报 UNKNOWN，不再有 DONE / CANCELED / EXPIRED 三种说法。</p>
     *
     * @param status 状态码
     * @return 状态名
     */
    private String statusName(Integer status) {
        return status != null && status == UploadSession.STATUS_UPLOADING ? "UPLOADING" : "UNKNOWN";
    }

    private String human(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format("%.1f MB", bytes / 1024.0 / 1024);
        }
        return String.format("%.2f GB", bytes / 1024.0 / 1024 / 1024);
    }
}
