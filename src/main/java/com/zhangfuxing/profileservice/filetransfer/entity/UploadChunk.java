package com.zhangfuxing.profileservice.filetransfer.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 已落盘的分片记录，用于断点续传与幂等判断。
 *
 * <p>一个 500GB 的文件按 64MB 切分是 8000 行，量级完全可控；相比在会话表里存一大串位图，
 * 分片表更容易按需查询「还缺哪几片」，也不受字符串长度限制。</p>
 */
@Getter
@Setter
@Entity
@Table(name = "t_upload_chunk",
        uniqueConstraints = @UniqueConstraint(name = "uk_chunk", columnNames = {"upload_id", "chunk_index"}),
        indexes = @Index(name = "idx_chunk_upload", columnList = "upload_id"))
public class UploadChunk {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "upload_id", length = 64, nullable = false)
    private String uploadId;

    @Column(name = "chunk_index", nullable = false)
    private Integer chunkIndex;

    @Column(name = "chunk_size", nullable = false)
    private Long chunkSize;

    /** 客户端可选上报的 CRC32，用于分片级校验 */
    @Column(name = "crc32", length = 16)
    private String crc32;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;
}
