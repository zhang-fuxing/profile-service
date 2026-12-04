package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import com.zhangfuxing.profileservice.filetransfer.dto.UploadedFile;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * 文件元数据登记。单文件上传、批量上传、zip 解压、分片上传都走这里，
 * 保证四种入口写出来的记录口径一致。
 */
@Slf4j
@Service
public class FileRecordService {

    private final FileRecordRepository repository;
    private final OwnerContext ownerContext;
    private final QuotaService quotaService;

    public FileRecordService(FileRecordRepository repository, OwnerContext ownerContext,
                             QuotaService quotaService) {
        this.repository = repository;
        this.ownerContext = ownerContext;
        this.quotaService = quotaService;
    }

    /**
     * 登记一条文件记录。
     *
     * @param sha256         整文件哈希，可为空
     * @param sha256Verified 该哈希是否由服务端亲自算出来（决定它能不能当秒传源）
     */
    public UploadedFile register(String rootId, String relPath, String fileName, long size,
                                 String sha256, boolean sha256Verified, String mimeType, String source) {
        String pathHash = pathHash(rootId, relPath);
        FileRecord record = repository.findByRootIdAndPathHash(rootId, pathHash).orElseGet(FileRecord::new);
        if (record.getId() == null) {
            record.setFileId(UUID.randomUUID().toString().replace("-", ""));
        }
        record.setRootId(rootId);
        record.setRelPath(relPath);
        record.setPathHash(pathHash);
        record.setOriginalName(fileName);
        record.setExt(PathGuard.extOf(fileName));
        record.setFileSize(size);
        record.setSha256(sha256);
        // 覆盖写时这里必须整体重置：新内容没被服务端校验过，就不能继承旧记录的信任状态
        record.setSha256Verified(sha256Verified ? 1 : 0);
        record.setMimeType(mimeType);
        record.setSource(source);
        // 归属信息在落库这一刻固化：后面主体验证方式再改，历史账本仍然口径一致
        OwnerContext.Owner owner = ownerContext.current();
        record.setClientIp(owner.ip());
        record.setOwnerSubject(owner.subject());
        record.setStatus(0);
        record.setCreateTime(LocalDateTime.now());
        repository.save(record);
        // 用量变了，配额缓存立刻作废，避免调用方刚传完就看到"已用"没更新
        quotaService.invalidate();

        return UploadedFile.builder()
                .fileId(record.getFileId())
                .rootId(rootId)
                .relPath(relPath)
                .fileName(fileName)
                .size(size)
                .sha256(sha256)
                .mimeType(mimeType)
                .source(source)
                .skipped(false)
                .build();
    }

    /** 按目标路径查已存在的记录，批量断点查询用它判断文件是否已经完整存在 */
    public Optional<FileRecord> findByPath(String rootId, String relPath) {
        return repository.findByRootIdAndPathHash(rootId, pathHash(rootId, relPath));
    }

    /**
     * 由服务端重算哈希，把记录标成「已校验」，顺便纠正历史上被客户端写错的哈希。
     *
     * <p>这是把老数据接进秒传信任链的入口：升级前落库的记录一律视为未校验，
     * 要么重传一次，要么走这里重算一次。</p>
     */
    public FileRecord verifyDigest(FileRecord record, Path realFile) {
        try {
            String actual = Hashing.sha256Of(realFile);
            if (record.getSha256() != null && !actual.equalsIgnoreCase(record.getSha256())) {
                log.warn("记录 {} 的哈希与磁盘实际内容不符（库内 {} / 实际 {}），以实际为准",
                        record.getFileId(), record.getSha256(), actual);
            }
            record.setSha256(actual);
            record.setSha256Verified(1);
            record.setFileSize(Files.size(realFile));
            return repository.save(record);
        } catch (IOException e) {
            throw new BizException(50014, "读取文件计算哈希失败: " + e.getMessage());
        }
    }

    public UploadedFile skipped(String rootId, String relPath, String fileName) {        FileRecord exist = repository.findByRootIdAndPathHash(rootId, pathHash(rootId, relPath)).orElse(null);
        return UploadedFile.builder()
                .fileId(exist == null ? null : exist.getFileId())
                .rootId(rootId)
                .relPath(relPath)
                .fileName(fileName)
                .size(exist == null ? 0 : exist.getFileSize())
                .sha256(exist == null ? null : exist.getSha256())
                .mimeType(exist == null ? null : exist.getMimeType())
                .skipped(true)
                .build();
    }

    public static String pathHash(String rootId, String relPath) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest((rootId + "/" + relPath).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
