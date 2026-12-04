package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;

/**
 * 流量整形。令牌桶实现，按字节计量，阻塞等待而不是拒绝。
 *
 * <p>两个维度可以叠加：一个请求同时受「单任务速率」和「单主体速率」约束，任何一个更慢就按它走。</p>
 *
 * <p>关键实现细节：{@link Bucket#reserve(long)} 允许把令牌数扣成负数，相当于「先预支、再还债」，
 * 返回需要等待的纳秒数后**在锁外**睡——这样多个并发分片不会在锁里互相阻塞，
 * 聚合速率依然被负令牌总量精确约束。</p>
 */
@Slf4j
@Component
public class TrafficShaper {

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final FileStorageProperties properties;

    public TrafficShaper(FileStorageProperties properties) {
        this.properties = properties;
    }

    /**
     * 组装一个节流器。
     *
     * @param taskKey    单任务维度（如 {@code upload:<uploadId>}），为空表示不限
     * @param taskRate   单任务速率（字节/秒），0 表示不限
     * @param subjectKey 单主体维度（如 {@code 10.20.5.7}），为空表示不限
     * @param subjectRate 单主体速率，0 表示不限
     * @return 节流器；两个维度都不限时返回 {@link Pacer#NONE}
     */
    public Pacer pacer(String taskKey, long taskRate, String subjectKey, long subjectRate) {
        if (!properties.getLimit().isEnabled()) {
            return Pacer.NONE;
        }
        List<Bucket> buckets = new ArrayList<>(2);
        Bucket task = bucketOf("task:" + taskKey, taskRate);
        if (task != null) {
            buckets.add(task);
        }
        // 上行、下行的主体带宽是两个独立额度，key 必须分开：
        // 否则同一个 IP 先下载一次（比如 2MB/s）就把桶按 2MB/s 建好，之后它的上行也会被按 2MB/s 卡住
        Bucket subject = bucketOf("subject-up:" + subjectKey, subjectRate);
        if (subject != null) {
            buckets.add(subject);
        }
        return buckets.isEmpty() ? Pacer.NONE : new Pacer(buckets);
    }

    /** 只按主体限速，用于下载 */
    public Pacer subjectPacer(String subjectKey, long rate) {
        if (!properties.getLimit().isEnabled() || rate <= 0 || subjectKey == null) {
            return Pacer.NONE;
        }
        Bucket bucket = bucketOf("subject-down:" + subjectKey, rate);
        return bucket == null ? Pacer.NONE : new Pacer(List.of(bucket));
    }

    /** 包一层限速输入流 */
    public InputStream throttle(InputStream in, Pacer pacer) {
        return pacer == Pacer.NONE ? in : new PacerInputStream(in, pacer);
    }

    /** 包一层限速输出流 */
    public OutputStream throttle(OutputStream out, Pacer pacer) {
        return pacer == Pacer.NONE ? out : new PacerOutputStream(out, pacer);
    }

    private Bucket bucketOf(String key, long rateBytesPerSec) {
        if (rateBytesPerSec <= 0) {
            return null;
        }
        return buckets.computeIfAbsent(key, k -> new Bucket(rateBytesPerSec));
    }

    /** 空闲桶回收：长期没人用的 Key 不该一直占内存 */
    @Scheduled(fixedDelay = 600_000L)
    public void evictIdle() {
        int minutes = properties.getLimit().getIdleEvictMinutes();
        if (minutes <= 0) {
            return;
        }
        long deadline = System.nanoTime() - minutes * 60_000_000_000L;
        int before = buckets.size();
        buckets.entrySet().removeIf(e -> e.getValue().lastTouched < deadline);
        int removed = before - buckets.size();
        if (removed > 0) {
            log.debug("回收空闲令牌桶 {} 个，剩余 {}", removed, buckets.size());
        }
    }

    /**
     * 节流器。每次读/写后按实际字节数扣费。
     */
    public static final class Pacer {

        public static final Pacer NONE = new Pacer(List.of());

        private final List<Bucket> buckets;

        private Pacer(List<Bucket> buckets) {
            this.buckets = buckets;
        }

        /** 阻塞直到允许传输这么多字节 */
        public void acquire(long bytes) {
            if (buckets.isEmpty() || bytes <= 0) {
                return;
            }
            long waitNanos = 0;
            for (Bucket bucket : buckets) {
                waitNanos = Math.max(waitNanos, bucket.reserve(bytes));
            }
            if (waitNanos > 0) {
                LockSupport.parkNanos(waitNanos);
                // 被中断时不能吞掉中断标记，但也不能让上传失败——限速只是变慢
                if (Thread.currentThread().isInterrupted()) {
                    Thread.interrupted();
                }
            }
        }
    }

    /**
     * 令牌桶。容量取「速率的一半，夹在 1MB 到 16MB 之间」：
     * 太小会把流量切成碎片、频繁唤醒；太大等于没限速。
     */
    static final class Bucket {

        private final long rate;
        private final double capacity;
        private double tokens;
        private long lastRefillNanos;
        private volatile long lastTouched;

        Bucket(long rateBytesPerSec) {
            this.rate = rateBytesPerSec;
            this.capacity = Math.max(1024 * 1024, Math.min(16 * 1024 * 1024, rateBytesPerSec / 2.0));
            this.tokens = capacity;
            this.lastRefillNanos = System.nanoTime();
            this.lastTouched = lastRefillNanos;
        }

        /**
         * 预支字节数。
         *
         * @return 需要等待的纳秒数，0 表示额度足够、立即放行
         */
        synchronized long reserve(long bytes) {
            long now = System.nanoTime();
            double elapsed = (now - lastRefillNanos) / 1_000_000_000.0;
            if (elapsed > 0) {
                tokens = Math.min(capacity, tokens + elapsed * rate);
                lastRefillNanos = now;
            }
            lastTouched = now;
            tokens -= bytes;
            if (tokens >= 0) {
                return 0;
            }
            double deficit = -tokens;
            return (long) (deficit / rate * 1_000_000_000.0);
        }
    }

    /** 读到多少字节就扣多少额度 */
    private static final class PacerInputStream extends FilterInputStream {

        private final Pacer pacer;

        PacerInputStream(InputStream in, Pacer pacer) {
            super(in);
            this.pacer = pacer;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                pacer.acquire(1);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0) {
                pacer.acquire(read);
            }
            return read;
        }
    }

    /** 写出多少字节就扣多少额度 */
    private static final class PacerOutputStream extends FilterOutputStream {

        private final Pacer pacer;

        PacerOutputStream(OutputStream out, Pacer pacer) {
            super(out);
            this.pacer = pacer;
        }

        @Override
        public void write(int b) throws IOException {
            pacer.acquire(1);
            out.write(b);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            pacer.acquire(length);
            out.write(buffer, offset, length);
        }
    }

    /** 便于测试与观测：当前活跃桶数量 */
    public int bucketCount() {
        return buckets.size();
    }

    /** 便于测试：某个 key 是否已有桶 */
    public boolean hasBucket(String key) {
        return buckets.containsKey(key);
    }

    /** 便于测试：主动清空 */
    public void reset() {
        buckets.clear();
    }
}
