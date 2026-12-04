package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 单个分片落盘后的回执。
 */
public record ChunkResult(String uploadId, int chunkIndex, int uploadedCount, int chunkCount) {
}
