package com.zhangfuxing.profileservice.filetransfer.dto;

import java.util.List;

/**
 * 会话状态，断点续传时客户端据此算出还缺哪些分片。
 */
public record HugeStatus(
        String uploadId,
        String rootId,
        String relPath,
        String fileName,
        long totalSize,
        int chunkSize,
        int chunkCount,
        int uploadedCount,
        List<Integer> uploaded,
        String status,
        String createTime,
        String updateTime) {
}
