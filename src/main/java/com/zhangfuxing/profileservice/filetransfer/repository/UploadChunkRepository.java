package com.zhangfuxing.profileservice.filetransfer.repository;

import com.zhangfuxing.profileservice.filetransfer.entity.UploadChunk;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface UploadChunkRepository extends JpaRepository<UploadChunk, Long> {

    boolean existsByUploadIdAndChunkIndex(String uploadId, Integer chunkIndex);

    long countByUploadId(String uploadId);

    List<UploadChunk> findByUploadIdOrderByChunkIndexAsc(String uploadId);

    @Transactional
    void deleteByUploadId(String uploadId);
}
