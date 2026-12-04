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
 * 分片上传会话，一个会话对应一个大文件。
 *
 * <p>会话必须落库而不是放内存：几百 GB 要传几个小时，服务重启、会话漂移都不能丢进度，
 * 客户端靠 {@code uploadedCount} 和分片表就能算出还差哪几片。</p>
 *
 * <p><b>这张表只放「还在传」的会话</b>，一条会话的生命周期终点是删除而不是改状态：
 * 传完、取消、空闲超时被回收，三种结局都是把行删掉。历史版本里 DONE / CANCELED / EXPIRED
 * 三种状态没有任何读取方——续传只认上传中，管理页上它们只是噪音，还把「在途」挤出了视野。</p>
 */
@Getter
@Setter
@Entity
@Table(name = "t_upload_session", indexes = {
        @Index(name = "uk_upload_id", columnList = "upload_id", unique = true),
        @Index(name = "idx_session_path", columnList = "root_id,path_hash"),
        @Index(name = "idx_session_status", columnList = "status,update_time")
})
public class UploadSession {

    /**
     * 会话唯一的合法状态。字段与列保留只是为了兼容已有表结构（{@code status INT NOT NULL}
     * 没有默认值，实体不做映射的话 INSERT 会直接违反约束），代码里不再出现其它取值。
     */
    public static final int STATUS_UPLOADING = 0;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "upload_id", length = 64, nullable = false)
    private String uploadId;

    @Column(name = "root_id", length = 32, nullable = false)
    private String rootId;

    /** 相对安全目录的最终路径，含文件名 */
    @Column(name = "rel_path", length = 512, nullable = false)
    private String relPath;

    @Column(name = "path_hash", length = 64, nullable = false)
    private String pathHash;

    @Column(name = "file_name", length = 255, nullable = false)
    private String fileName;

    @Column(name = "total_size", nullable = false)
    private Long totalSize;

    @Column(name = "chunk_size", nullable = false)
    private Integer chunkSize;

    @Column(name = "chunk_count", nullable = false)
    private Integer chunkCount;

    @Column(name = "uploaded_count", nullable = false)
    private Integer uploadedCount = 0;

    /** 上传过程中的临时文件名，与目标同目录，保证完成后能原子改名 */
    @Column(name = "temp_name", length = 255, nullable = false)
    private String tempName;

    /** 恒为 {@link #STATUS_UPLOADING}；见类注释，留着只为兼容列定义 */
    @Column(name = "status", nullable = false)
    private Integer status = STATUS_UPLOADING;

    /** 客户端申请的单任务限速（字节/秒），0 或空表示不限；落库是为了断点续传时继续按原值限速 */
    @Column(name = "max_speed")
    private Long maxSpeed;

    /** 上传方地址，配额与运维观测用 */
    @Column(name = "client_ip", length = 64)
    private String clientIp;

    /** 计量主体：未完成会话的 total_size 就是「在途预留」，配额把它算进已用 */
    @Column(name = "owner_subject", length = 128)
    private String ownerSubject;

    /** 完成后回填的业务文件 ID */
    @Column(name = "file_id", length = 64)
    private String fileId;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    private LocalDateTime updateTime;
}
