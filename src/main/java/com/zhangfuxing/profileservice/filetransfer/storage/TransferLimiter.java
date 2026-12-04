package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.web.AuthContext;
import com.zhangfuxing.profileservice.filetransfer.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 上传/下载的统一入口封装：算出速率、卡住并发、登记到监控表、包上限速流。
 *
 * <p>控制器里只要一段 try-with-resources，四个维度全部生效，不用在每个接口里重复计算。</p>
 */
@Component
public class TransferLimiter {

    private final FileStorageProperties properties;
    private final TrafficShaper shaper;
    private final TransferTracker tracker;
    private final SubjectResolver subjects;

    private final ClientIpResolver clientIps;

    public TransferLimiter(FileStorageProperties properties, TrafficShaper shaper,
                           TransferTracker tracker, SubjectResolver subjects, ClientIpResolver clientIps) {
        this.properties = properties;
        this.shaper = shaper;
        this.tracker = tracker;
        this.subjects = subjects;
        this.clientIps = clientIps;
    }

    /**
     * 开启一次上传计量。
     *
     * @param kind        审计/监控用的类型名，如 SINGLE、CHUNK
     * @param uploadId    分片会话 id，普通上传传 null
     * @param relPath     目标路径，用于管理端展示
     * @param clientSpeed 客户端在 init 时申请的上限，0 表示没提；只能比服务端策略更低
     */
    public Session openUpload(HttpServletRequest request, String kind, String uploadId,
                              String relPath, long clientSpeed) {
        String ip = clientIps.resolve(request);
        int maxActive = properties.getLimit().isEnabled() ? maxActiveOf(ip) : 0;
        if (maxActive > 0 && tracker.activeTasksOf(ip) >= maxActive) {
            throw new BizException(42900, "同一来源同时进行的上传任务已达上限 " + maxActive + "，请等待已上传任务结束");
        }
        String subject = subjects.subjectOf(ip, AuthContext.of(request).name());
        long taskRate = taskRate(clientSpeed);
        long subjectRate = uploadRateOf(ip);
        TransferTracker.Handle handle = tracker.begin("UPLOAD", uploadId, relPath, ip,
                AuthContext.of(request).name());
        TrafficShaper.Pacer pacer = shaper.pacer(
                uploadId != null ? "upload:" + uploadId : "req:" + handle.id(),
                taskRate, subject, subjectRate);
        return new Session(shaper, tracker, handle, pacer);
    }

    /** 开启一次下载计量，只受单主体带宽约束 */
    public Session openDownload(HttpServletRequest request, String name) {
        String ip = clientIps.resolve(request);
        String subject = subjects.subjectOf(ip, AuthContext.of(request).name());
        TransferTracker.Handle handle = tracker.begin("DOWNLOAD", null, name, ip,
                AuthContext.of(request).name());
        TrafficShaper.Pacer pacer = shaper.subjectPacer(subject, downloadRateOf(ip));
        return new Session(shaper, tracker, handle, pacer);
    }

    /** 单任务速率：客户端申请值只能下调，不能突破服务端策略 */
    public long taskRate(long clientSpeed) {
        long configured = bytes(properties.getLimit().getDefaultUploadSpeed());
        if (clientSpeed <= 0) {
            return configured;
        }
        return configured > 0 ? Math.min(configured, clientSpeed) : clientSpeed;
    }

    public long uploadRateOf(String ip) {
        return ruleOf(ip)
                .map(FileStorageProperties.LimitRule::getUploadSpeed)
                .map(this::bytes)
                .orElseGet(() -> bytes(properties.getLimit().getDefaultSubjectUploadSpeed()));
    }

    public long downloadRateOf(String ip) {
        return ruleOf(ip)
                .map(FileStorageProperties.LimitRule::getDownloadSpeed)
                .map(this::bytes)
                .orElseGet(() -> bytes(properties.getLimit().getDefaultSubjectDownloadSpeed()));
    }

    public int maxActiveOf(String ip) {
        return ruleOf(ip)
                .map(FileStorageProperties.LimitRule::getMaxActiveUploads)
                .orElseGet(properties.getLimit()::getMaxActiveUploadsPerSubject);
    }

    /**
     * 命中的规则：最具体优先（精确 IP > 最长前缀），不按书写顺序。
     */
    public Optional<FileStorageProperties.LimitRule> ruleOf(String ip) {
        List<FileStorageProperties.LimitRule> rules = properties.getLimit().getRules();
        if (rules == null || rules.isEmpty() || ip == null) {
            return Optional.empty();
        }
        return rules.stream()
                .filter(rule -> rule.getIp() != null && NetMatcher.matches(rule.getIp(), ip))
                .max(Comparator.comparingInt(rule -> NetMatcher.specificity(rule.getIp())));
    }

    private long bytes(DataSize size) {
        return size == null ? 0 : size.toBytes();
    }

    /**
     * 一次传输的上下文。
     */
    public static final class Session implements AutoCloseable {

        private final TrafficShaper shaper;
        private final TransferTracker tracker;
        private final TransferTracker.Handle handle;
        private final TrafficShaper.Pacer pacer;

        private Session(TrafficShaper shaper, TransferTracker tracker,
                        TransferTracker.Handle handle, TrafficShaper.Pacer pacer) {
            this.shaper = shaper;
            this.tracker = tracker;
            this.handle = handle;
            this.pacer = pacer;
        }

        public InputStream wrap(InputStream in) {
            return shaper.throttle(tracker.counting(in, handle), pacer);
        }

        public OutputStream wrap(OutputStream out) {
            return shaper.throttle(tracker.counting(out, handle), pacer);
        }

        public TrafficShaper.Pacer pacer() {
            return pacer;
        }

        @Override
        public void close() {
            handle.close();
        }
    }
}
