package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.entity.AuditLog;
import com.zhangfuxing.profileservice.filetransfer.repository.AuditLogRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 审计日志写入与清理。
 *
 * <p>写审计必须「绝不拖垮业务」：单独事务（{@code REQUIRES_NEW}），失败只打日志。
 * 否则一次磁盘写满就会让上传接口报错，本末倒置。</p>
 */
@Slf4j
@Service
public class AuditService {

    private final AuditLogRepository auditLogRepository;
    private final FileStorageProperties properties;

    public AuditService(AuditLogRepository auditLogRepository, FileStorageProperties properties) {
        this.auditLogRepository = auditLogRepository;
        this.properties = properties;
    }

    /** 是否记录本次请求 */
    public boolean enabled() {
        return properties.getAudit().isEnabled();
    }

    /** 分片请求是否跳过 */
    public boolean skipChunk() {
        return properties.getAudit().isSkipChunkRequests();
    }

    /**
     * 落一条审计。异常全部吞掉并降级为日志，不影响主流程。
     */
    public void record(AuditLog auditLog) {
        try {
            auditLogRepository.save(auditLog);
        } catch (Exception e) {
            log.warn("审计日志写入失败 uri={} action={} : {}",
                    auditLog.getUri(), auditLog.getAction(), e.getMessage());
        }
    }

    /**
     * 每天凌晨 3:30 清理超过保留期的审计日志。
     */
    @Scheduled(cron = "0 30 3 * * ?")
    @Transactional
    public void cleanExpired() {
        int days = properties.getAudit().getRetentionDays();
        if (days <= 0) {
            return;
        }
        LocalDateTime before = LocalDateTime.now().minusDays(days);
        int deleted = auditLogRepository.deleteBefore(before);
        if (deleted > 0) {
            log.info("清理审计日志 {} 条（早于 {}）", deleted, before);
        }
    }
}
