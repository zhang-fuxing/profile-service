package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import com.zhangfuxing.profileservice.filetransfer.enums.OverwritePolicy;
import com.zhangfuxing.profileservice.filetransfer.dto.InstantResult;
import com.zhangfuxing.profileservice.filetransfer.dto.UploadedFile;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/**
 * 秒传：客户端先报内容哈希，服务端发现已有同内容文件时直接在目标路径建立硬链接，
 * 一个字节都不用传。
 *
 * <p>优先用硬链接而不是复制——几百 GB 的文件复制一份等于白做。硬链接失败（跨分区、
 * 文件系统不支持）时，只有小文件才退化为复制，超过阈值直接放弃秒传，让客户端走分片。</p>
 *
 * <p>安全性上注意：本服务的写入永远是「临时文件 + rename」，不会原地改写，
 * 所以硬链接共享 inode 不会导致改一个文件影响另一个。</p>
 */
@Slf4j
@Service
public class InstantUploadService {

    private final StorageRegistry registry;
    private final PathGuard pathGuard;
    private final PathLocks locks;
    private final TargetResolver targets;
    private final FileRecordRepository repository;
    private final FileRecordService fileRecords;
    private final FileStorageProperties properties;

    public InstantUploadService(StorageRegistry registry,
                                PathGuard pathGuard,
                                PathLocks locks,
                                TargetResolver targets,
                                FileRecordRepository repository,
                                FileRecordService fileRecords,
                                FileStorageProperties properties) {
        this.registry = registry;
        this.pathGuard = pathGuard;
        this.locks = locks;
        this.targets = targets;
        this.repository = repository;
        this.fileRecords = fileRecords;
        this.properties = properties;
    }

    public InstantResult instant(String rootId, String relPath, long totalSize,
                                 String sha256, OverwritePolicy policy) {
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
        if (!StringUtils.hasText(sha256)) {
            return InstantResult.miss("未提供 sha256，无法判断是否可秒传");
        }
        if (totalSize <= 0) {
            return InstantResult.miss("文件大小无效");
        }

        String hash = sha256.trim().toLowerCase(Locale.ROOT);
        boolean requireVerified = properties.getHuge().isRequireVerifiedInstantSource();
        List<FileRecord> candidates = repository.findBySha256AndStatusOrderByIdAsc(hash, 0);
        Path source = null;
        FileRecord sourceRecord = null;
        boolean sawUnverified = false;
        for (FileRecord candidate : candidates) {
            // 客户端报的哈希只能当「要找什么」，不能当「内容是什么」：只有服务端亲自算过哈希的
            // 记录才允许当源，否则报一个别人的哈希就能在任意路径上创建内容不符的文件
            if (requireVerified && !isVerified(candidate)) {
                sawUnverified = true;
                continue;
            }
            try {
                Path path = pathGuard.resolve(candidate.getRootId(), candidate.getRelPath());
                // 记录可能与磁盘不一致（被外部删除），必须以实际文件为准
                if (Files.isRegularFile(path) && Files.size(path) == totalSize) {
                    source = path;
                    sourceRecord = candidate;
                    break;
                }
            } catch (Exception e) {
                log.debug("跳过不可用的秒传源 {}: {}", candidate.getRelPath(), e.getMessage());
            }
        }
        if (source == null) {
            if (sawUnverified) {
                return InstantResult.miss("存在同内容哈希的文件，但其哈希未经服务端校验，不接受作为秒传源；"
                        + "请正常上传一次，或由管理员对该记录重算校验");
            }
            return InstantResult.miss("未找到内容相同的已有文件");
        }

        Path linkSource = source;
        FileRecord mimeSource = sourceRecord;
        return locks.withLock(target.getParent(), () -> {
            try {
                Path parent = target.getParent();
                Files.createDirectories(parent);
                SafeWrite.assertNoSymlink(root.realPath(), parent);

                Path finalTarget = targets.resolve(target, policy);
                if (finalTarget == null) {
                    UploadedFile skipped = fileRecords.skipped(rootId, normalized, fileName);
                    return new InstantResult(true, "SKIP", skipped, "目标已存在，按策略跳过");
                }

                String strategy;
                try {
                    Files.deleteIfExists(finalTarget);
                    Files.createLink(finalTarget, linkSource);
                    strategy = "LINK";
                } catch (IOException | UnsupportedOperationException e) {
                    long maxCopy = properties.getHuge().getInstantCopyMaxSize();
                    if (totalSize > maxCopy) {
                        return InstantResult.miss("硬链接不可用（可能跨分区），且文件超过复制阈值，请走分片上传");
                    }
                    Files.copy(linkSource, finalTarget, StandardCopyOption.REPLACE_EXISTING);
                    strategy = "COPY";
                }

                String rel = root.realPath().relativize(finalTarget).toString().replace('\\', '/');
                // 新记录继承源的信任状态：硬链接/复制出来的字节与已校验源逐字节相同
                UploadedFile file = fileRecords.register(rootId, rel, finalTarget.getFileName().toString(),
                        totalSize, hash, isVerified(mimeSource), mimeSource.getMimeType(), "INSTANT");
                log.info("秒传命中 {} -> {}（{}）", linkSource, rel, strategy);
                return new InstantResult(true, strategy, file, null);
            } catch (IOException e) {
                throw new BizException(50013, "秒传落盘失败: " + e.getMessage());
            }
        });
    }

    /** 记录的哈希是否由服务端亲自算出并核对过（老数据这一列为 0，视为不可信） */
    private boolean isVerified(FileRecord record) {
        return record != null && record.getSha256Verified() != null && record.getSha256Verified() == 1;
    }
}
