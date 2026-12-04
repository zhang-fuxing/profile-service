package com.zhangfuxing.profileservice.filetransfer.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 文件元数据。
 *
 * <p>不存目录树本身——磁盘上就是真实目录结构，这里只登记文件。
 * 唯一约束建在 (root_id, path_hash) 上而不是 (root_id, rel_path)，
 * 因为 MySQL/Oracle 对长字符列建索引有字节长度限制，用路径摘要可跨库通用。</p>
 */
@Getter
@Setter
@Entity
@Table(name = "t_file_record", indexes = {
        @Index(name = "uk_file_id", columnList = "file_id", unique = true),
        @Index(name = "uk_root_path", columnList = "root_id,path_hash", unique = true),
        @Index(name = "idx_sha256", columnList = "sha256"),
        @Index(name = "idx_root_rel", columnList = "root_id,rel_path"),
        @Index(name = "idx_owner_subject", columnList = "owner_subject,status")
})
public class FileRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 对外暴露的业务无关唯一标识，下载链接只认它 */
    @Column(name = "file_id", length = 64, nullable = false)
    private String fileId;

    /** 所属安全目录 id */
    @Column(name = "root_id", length = 32, nullable = false)
    private String rootId;

    /** 相对安全目录的路径，斜杠分隔，如 项目A/2026/报告.pdf */
    @Column(name = "rel_path", length = 512, nullable = false)
    private String relPath;

    /** rel_path 的 SHA-256，用于唯一约束 */
    @Column(name = "path_hash", length = 64, nullable = false)
    private String pathHash;

    /** 原始文件名 */
    @Column(name = "original_name", length = 255, nullable = false)
    private String originalName;

    @Column(name = "ext", length = 32)
    private String ext;

    /** 字节数，避开 size 这个在各库中语义不一的词 */
    @Column(name = "file_size", nullable = false)
    private Long fileSize;

    @Column(name = "sha256", length = 64)
    private String sha256;

    /**
     * sha256 是否由服务端亲自读盘算出并核对过。
     *
     * <p>只有 1 的记录才允许作为秒传源：客户端报的哈希只是「要校验的目标」，
     * 不能当成内容凭据——否则随便报一个已有文件的哈希，就能在任意路径上"秒传"出
     * 一个路径与内容不一致的文件。</p>
     */
    @Column(name = "sha256_verified", nullable = false)
    private Integer sha256Verified = 0;

    /** Tika 探测出的真实 MIME */
    @Column(name = "mime_type", length = 128)
    private String mimeType;

    /** 上传来源：SINGLE / BATCH / ZIP / HUGE */
    @Column(name = "source", length = 16)
    private String source;

    /** 上传方地址，运维排查与按 IP 粒度分析用 */
    @Column(name = "client_ip", length = 64)
    private String clientIp;

    /** 计量主体，配额账本按它聚合（主体验证方式变了也不用改账本口径） */
    @Column(name = "owner_subject", length = 128)
    private String ownerSubject;

    /** 0 正常，1 已进回收站 */
    @Column(name = "status", nullable = false)
    private Integer status = 0;

    /** 进入回收站的时间，为空表示未删除 */
    @Column(name = "delete_time")
    private LocalDateTime deleteTime;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    /** 是否处于正常状态 */
    public boolean isActive() {
        return status == null || status == 0;
    }
}
