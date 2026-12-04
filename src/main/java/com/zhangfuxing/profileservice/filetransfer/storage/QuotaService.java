package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.entity.UploadSession;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import com.zhangfuxing.profileservice.filetransfer.repository.UploadSessionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 容量配额：全局一份、按主体一份，与磁盘水位（{@link DiskGuard}）一起构成三层保护。
 *
 * <p>账本口径是「库里已有文件之和 + 在途上传会话之和」，不是内存计数器：
 * 进程重启、多实例部署都不会算错。内存里只多记一份「刚刚放行、还没落库」的预留量，
 * 用来挡住同一瞬间的并发请求把额度一起超额订出去。</p>
 *
 * <p>在途会话之所以要算进已用：{@code init} 时已经 {@code setLength} 预分配了整份磁盘，
 * 它虽然还不是正式文件，但空间确实被占了——尤其是几百 GB 的上传要传好几天。</p>
 */
@Slf4j
@Component
public class QuotaService {

    /**
     * 一次额度的对外视图。
     *
     * @param subject         主体标识
     * @param subjectUsed     该主体已用（含在途会话）
     * @param subjectLimit    该主体额度，0 表示不限
     * @param globalUsed      全库已用（含在途会话）
     * @param globalLimit     全局额度，0 表示不限
     * @param reservedBytes   已放行但还没落库的预留量
     * @param remainingBytes  还能再写多少，{@code Long.MAX_VALUE} 表示不限
     */
    public record Snapshot(String subject, long subjectUsed, long subjectLimit,
                           long globalUsed, long globalLimit, long reservedBytes, long remainingBytes) {

        public boolean unlimited() {
            return remainingBytes == Long.MAX_VALUE;
        }
    }

    private final FileRecordRepository fileRecords;
    private final UploadSessionRepository sessions;
    private final FileStorageProperties properties;
    private final OwnerContext ownerContext;
    /** 已放行未落库的预留量，key 为主体 */
    private final Map<String, AtomicLong> reserved = new ConcurrentHashMap<>();
    /** 聚合结果缓存，key 为 total / subject:<x> */
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public QuotaService(FileRecordRepository fileRecords, UploadSessionRepository sessions,
                        FileStorageProperties properties, OwnerContext ownerContext) {
        this.fileRecords = fileRecords;
        this.sessions = sessions;
        this.properties = properties;
        this.ownerContext = ownerContext;
    }

    /** 当前请求的额度视图 */
    public Snapshot snapshot() {
        return snapshot(ownerContext.current().subject());
    }

    /** 指定主体的额度视图 */
    public Snapshot snapshot(String subject) {
        long globalUsed = globalUsed();
        long globalLimit = bytes(properties.getQuota().getTotalLimit());
        long subjectUsed = subjectUsed(subject);
        long subjectLimit = subjectLimitOf(ownerContext.current().ip(), subject);
        long reservedNow = reservedOf(subject);
        long remaining = Long.MAX_VALUE;
        if (globalLimit > 0) {
            remaining = Math.min(remaining, globalLimit - globalUsed - reservedNow);
        }
        if (subjectLimit > 0) {
            remaining = Math.min(remaining, subjectLimit - subjectUsed - reservedNow);
        }
        if (remaining != Long.MAX_VALUE) {
            remaining = Math.max(0, remaining);
        }
        return new Snapshot(subject, subjectUsed, subjectLimit, globalUsed, globalLimit, reservedNow, remaining);
    }

    /** 当前请求能否再写这么多字节，不能则抛 42901 */
    public void assertFits(long addBytes) {
        OwnerContext.Owner owner = ownerContext.current();
        assertFits(owner, addBytes);
    }

    public void assertFits(OwnerContext.Owner owner, long addBytes) {
        if (!properties.getQuota().isEnabled() || addBytes <= 0) {
            return;
        }
        Snapshot snapshot = snapshot(owner.subject());
        if (snapshot.unlimited() || addBytes <= snapshot.remainingBytes()) {
            return;
        }
        throw new BizException(42901, String.format(
                "配额不足，已拒绝写入：需要 %s，剩余 %s（主体已用 %s / 额度 %s，全库已用 %s / 额度 %s）",
                human(addBytes), human(snapshot.remainingBytes()),
                human(snapshot.subjectUsed()), limitText(snapshot.subjectLimit()),
                human(snapshot.globalUsed()), limitText(snapshot.globalLimit())));
    }

    /**
     * 预占额度。用法与 try-with-resources 搭配：
     * <pre>
     * try (QuotaService.Reservation r = quota.reserve(size)) {
     *     ... 落盘 ...
     *     r.commit();
     * }
     * </pre>
     * 不 commit 直接关闭等于放弃这次写入，额度原样退回。
     */
    public Reservation reserve(long bytes) {
        OwnerContext.Owner owner = ownerContext.current();
        if (!properties.getQuota().isEnabled() || bytes <= 0) {
            return new Reservation(this, owner.subject(), 0);
        }
        assertFits(owner, bytes);
        reserved.computeIfAbsent(owner.subject(), key -> new AtomicLong()).addAndGet(bytes);
        return new Reservation(this, owner.subject(), bytes);
    }

    /** 落库后调用：把缓存打掉，下一次查询立刻反映最新用量 */
    public void invalidate() {
        cache.clear();
    }

    // ------------------------------------------------------------------ 内部实现

    private long globalUsed() {
        long records = cached("total:records", fileRecords::sumActiveSize);
        long inflight = cached("total:inflight",
                () -> sessions.sumTotalSizeByStatus(UploadSession.STATUS_UPLOADING));
        return records + inflight;
    }

    private long subjectUsed(String subject) {
        if (subject == null) {
            return globalUsed();
        }
        long records = cached("subject:records:" + subject,
                () -> fileRecords.sumActiveSizeBySubject(subject));
        long inflight = cached("subject:inflight:" + subject,
                () -> sessions.sumTotalSizeByStatusAndSubject(UploadSession.STATUS_UPLOADING, subject));
        return records + inflight;
    }

    /** 额度取「默认值」与「命中规则」中更具体的那个，规则没写就回落默认 */
    private long subjectLimitOf(String ip, String subject) {
        List<FileStorageProperties.QuotaRule> rules = properties.getQuota().getRules();
        if (rules != null && !rules.isEmpty() && ip != null) {
            Optional<FileStorageProperties.QuotaRule> matched = rules.stream()
                    .filter(rule -> rule.getIp() != null && NetMatcher.matches(rule.getIp(), ip))
                    .max(Comparator.comparingInt(rule -> NetMatcher.specificity(rule.getIp())));
            if (matched.isPresent() && matched.get().getLimit() != null) {
                return bytes(matched.get().getLimit());
            }
        }
        return bytes(properties.getQuota().getDefaultSubjectLimit());
    }

    private long reservedOf(String subject) {
        AtomicLong value = reserved.get(subject);
        return value == null ? 0 : value.get();
    }

    private void release(String subject, long bytes) {
        if (bytes <= 0) {
            return;
        }
        reserved.computeIfPresent(subject, (key, value) ->
                value.addAndGet(-bytes) <= 0 ? null : value);
    }

    private long cached(String key, java.util.function.LongSupplier supplier) {
        int ttlSeconds = Math.max(1, properties.getQuota().getCacheSeconds());
        long now = System.currentTimeMillis();
        Cached cached = cache.get(key);
        if (cached != null && cached.expireAt > now) {
            return cached.value;
        }
        long value;
        try {
            value = supplier.getAsLong();
        } catch (Exception e) {
            log.warn("配额聚合查询失败，按 0 处理 [{}]: {}", key, e.getMessage());
            return 0;
        }
        cache.put(key, new Cached(value, now + ttlSeconds * 1000L));
        return value;
    }

    private long bytes(DataSize size) {
        return size == null ? 0 : size.toBytes();
    }

    private String limitText(long limit) {
        return limit <= 0 ? "不限" : human(limit);
    }

    private String human(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        double value = bytes;
        String[] units = {"B", "KB", "MB", "GB", "TB", "PB"};
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format("%.2f %s", value, units[unit]);
    }

    private record Cached(long value, long expireAt) {
    }

    /**
     * 一次额度预占。关闭时未提交的部分自动退回。
     */
    public static final class Reservation implements AutoCloseable {

        private final QuotaService service;
        private final String subject;
        private final long bytes;
        private boolean committed;

        private Reservation(QuotaService service, String subject, long bytes) {
            this.service = service;
            this.subject = subject;
            this.bytes = bytes;
        }

        /** 落盘成功：预留量转成已用，并刷新缓存 */
        public void commit() {
            if (committed) {
                return;
            }
            committed = true;
            service.release(subject, bytes);
            service.invalidate();
        }

        @Override
        public void close() {
            if (!committed) {
                service.release(subject, bytes);
            }
        }
    }
}
