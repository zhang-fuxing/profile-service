package com.zhangfuxing.profileservice.filetransfer.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 操作审计日志。
 *
 * <p>只记录「谁、从哪、对什么、做了什么、结果如何」，不记录文件内容。
 * 表结构只用到 bigint / varchar / int / datetime，保证在 SQLite、MySQL、PostgreSQL、
 * 人大金仓上都能直接建出来。</p>
 */
@Data
@Entity
@Table(name = "t_audit_log", indexes = {
        @Index(name = "idx_audit_time", columnList = "create_time"),
        @Index(name = "idx_audit_principal", columnList = "principal"),
        @Index(name = "idx_audit_action", columnList = "action")
})
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /** 调用方名称：API Key 的名字、signed-link、anonymous */
    @Column(name = "principal", length = 64)
    private String principal;

    /** 认证方式：KEY / SIGNED / NONE */
    @Column(name = "auth_mode", length = 16)
    private String authMode;

    @Column(name = "client_ip", length = 64)
    private String clientIp;

    @Column(name = "http_method", length = 16)
    private String httpMethod;

    /** 请求路径，不含查询串 */
    @Column(name = "uri", length = 512)
    private String uri;

    /** 归一化后的动作，见 AuditAction */
    @Column(name = "action", length = 32)
    private String action;

    @Column(name = "root_id", length = 32)
    private String rootId;

    @Column(name = "rel_path", length = 512)
    private String relPath;

    @Column(name = "file_id", length = 64)
    private String fileId;

    /** 1 成功，0 失败 */
    @Column(name = "success")
    private Integer success;

    @Column(name = "http_status")
    private Integer httpStatus;

    /** 业务错误码或异常摘要 */
    @Column(name = "message", length = 512)
    private String message;

    @Column(name = "cost_ms")
    private Long costMs;

    @Column(name = "create_time")
    private LocalDateTime createTime;
}
