package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 分片上传落定后的哈希补算。
 *
 * <p>为什么要有它：分片路径只有在 {@code complete?sha256=} 时才会把记录标成「已校验」，
 * 不传的时候哈希为空、内容没被服务端确认过，于是这个文件永远不能当秒传源——
 * 同一个文件第二次上传仍然要完整传一遍。补算是把这个缺口补上，
 * 但整文件读盘不能挂在上传请求上，所以放在这里的线程池里做。</p>
 *
 * <p><b>为什么要有界</b>：补算是纯粹的「以后有好处」，不产生任何当下收益。
 * 让它无限排队、无限开线程，就等于让上传为了一个后台优化付代价——
 * 磁盘 IO 被抢、队列涨到 OOM。所以线程数默认 1、队列有上限，满了直接丢并告警：
 * 最坏结果是这个文件不可信（还能用管理端重算），而不是服务被拖垮。</p>
 */
@Slf4j
@Service
public class HashBackfillService {

    private final FileRecordRepository records;
    private final FileRecordService fileRecords;
    private final PathGuard pathGuard;
    private final ExecutorService pool;
    /** 正在后台重算的文件 id：管理端连点同一个文件时不重复读盘 */
    private final Set<String> verifying = ConcurrentHashMap.newKeySet();
    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong done = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    public HashBackfillService(FileRecordRepository records,
                               FileRecordService fileRecords,
                               PathGuard pathGuard,
                               FileStorageProperties properties) {
        this.records = records;
        this.fileRecords = fileRecords;
        this.pathGuard = pathGuard;

        int threads = Math.max(1, properties.getHuge().getHashBackfillThreads());
        int queue = Math.max(1, properties.getHuge().getHashBackfillQueue());
        this.pool = new ThreadPoolExecutor(threads, threads, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queue),
                r -> {
                    Thread t = new Thread(r, "hash-backfill");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * 提交一个补算任务。调用方是上传线程，这里只做入队，不做 IO。
     *
     * @param submittedAt 提交时刻，用来识别「补算期间同一路径被重新写过」
     */
    public void submit(String fileId, String rootId, String relPath, long size, LocalDateTime submittedAt) {
        submitted.incrementAndGet();
        try {
            pool.execute(() -> run(fileId, rootId, relPath, size, submittedAt));
        } catch (RejectedExecutionException e) {
            failed.incrementAndGet();
            log.warn("哈希补算队列已满，跳过 {}（{}）；该文件仍可用管理端重算校验", relPath, size);
        }
    }

    private void run(String fileId, String rootId, String relPath, long size, LocalDateTime submittedAt) {
        try {
            FileRecord record = records.findByFileId(fileId).orElse(null);
            if (record == null || !Integer.valueOf(0).equals(record.getStatus())) {
                return;
            }
            // 已经有人把哈希填上了（客户端 complete 带了 sha256、或管理端重算过），不重复读盘
            if (record.getSha256() != null && !record.getSha256().isBlank()) {
                return;
            }
            // 提交之后这条记录被重新写过（同名覆盖上传会复用同一条记录并刷新 createTime），
            // 此时磁盘上的内容已经不是当初那一次上传的，补算出来的哈希会张冠李戴
            if (record.getCreateTime() != null && record.getCreateTime().isAfter(submittedAt)) {
                log.debug("哈希补算跳过 {}：记录已被后续上传覆盖", relPath);
                return;
            }
            Path real = pathGuard.resolve(rootId, relPath);
            if (!Files.isRegularFile(real)) {
                log.debug("哈希补算跳过 {}：文件已不在", relPath);
                return;
            }
            if (Files.size(real) != size) {
                log.debug("哈希补算跳过 {}：大小已变化", relPath);
                return;
            }
            fileRecords.verifyDigest(record, real);
            done.incrementAndGet();
            log.info("哈希补算完成 {}（{}），记录已可当秒传源", relPath, size);
        } catch (Exception e) {
            failed.incrementAndGet();
            // 补算失败不影响文件本身：内容已经落定，只是这条记录暂时不可信
            log.warn("哈希补算失败 {}：{}", relPath, e.getMessage());
        }
    }

    /** 队列里还有多少个任务，运维观测用 */
    public int pending() {
        return pool instanceof ThreadPoolExecutor executor ? executor.getQueue().size() : 0;
    }

    /**
     * 管理端「重算校验」的异步入口：不因为是已知哈希就跳过，目的就是和磁盘实际内容比对一遍。
     *
     * <p>为什么不在请求线程里算：几 GB 的文件要顺序读几十秒，HTTP 早超时了。这里只入队，
     * 接口立刻返回；页面刷新后看到 {@code sha256Verified} 变成 true 就说明算完了。</p>
     *
     * @param fileId 文件 id
     * @param rootId 安全目录 id
     * @param relPath 相对路径
     * @return true 表示已排队；false 表示这个文件已经有一个校验在跑
     */
    public boolean submitVerify(String fileId, String rootId, String relPath) {
        if (!verifying.add(fileId)) {
            return false;
        }
        submitted.incrementAndGet();
        try {
            pool.execute(() -> {
                try {
                    runVerify(fileId, rootId, relPath);
                } finally {
                    verifying.remove(fileId);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            verifying.remove(fileId);
            failed.incrementAndGet();
            throw new BizException(50301, "后台校验队列已满，请稍后再试");
        }
    }

    /**
     * 后台重算一条记录：读完整个文件、重算 SHA-256、按实际值覆盖库里的哈希。
     *
     * @param fileId  文件 id
     * @param rootId  安全目录 id
     * @param relPath 相对路径
     */
    private void runVerify(String fileId, String rootId, String relPath) {
        try {
            FileRecord record = records.findByFileId(fileId).orElse(null);
            if (record == null) {
                return;
            }
            Path real = pathGuard.resolve(rootId, relPath);
            if (!Files.isRegularFile(real)) {
                log.warn("后台校验放弃 {}：文件已不在磁盘上", relPath);
                failed.incrementAndGet();
                return;
            }
            fileRecords.verifyDigest(record, real);
            done.incrementAndGet();
            log.info("后台校验完成 {}（{} 字节），记录已可当秒传源", relPath, record.getFileSize());
        } catch (Exception e) {
            failed.incrementAndGet();
            // 校验失败不影响文件本身，记录保持「未校验」，可以再点一次
            log.warn("后台校验失败 {}：{}", relPath, e.getMessage());
        }
    }

    public long submittedCount() {
        return submitted.get();
    }

    public long doneCount() {
        return done.get();
    }

    public long failedCount() {
        return failed.get();
    }

    @PreDestroy
    public void shutdown() {
        // 停机时不等补算跑完：它只是优化，重启后新上传的文件会重新入队
        pool.shutdownNow();
    }
}
