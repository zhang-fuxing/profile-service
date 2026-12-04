package com.zhangfuxing.profileservice.filetransfer.dto;

import java.util.List;

/**
 * 单个文件的断点状态。
 *
 * @param state NONE 未开始 / UPLOADING 传输中 / DONE 已完成
 */
public record ResumeItem(
        String relPath,
        long size,
        String state,
        String uploadId,
        int chunkSize,
        int chunkCount,
        int uploadedCount,
        List<Integer> uploaded,
        String fileId) {
}
