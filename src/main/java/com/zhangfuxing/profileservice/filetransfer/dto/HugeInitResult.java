package com.zhangfuxing.profileservice.filetransfer.dto;

import java.util.List;

/**
 * 上传初始化结果。
 *
 * <p>{@code skipped=true} 表示这个文件不需要再传一个字节，此时 {@code fileId} 有值、
 * {@code uploadId} 为空，客户端直接收工。{@code skippedReason} 说明是哪一种：</p>
 * <ul>
 *   <li>{@code INSTANT}：客户端报的 sha256 命中了已有内容，服务端建了个硬链接（秒传）；</li>
 *   <li>{@code EXISTING}：目标路径已经有文件，按同名策略跳过。</li>
 * </ul>
 *
 * <p>{@code resumed=true} 表示复用了一个未完成的会话，客户端可跳过 {@code uploaded} 里的分片。</p>
 */
public record HugeInitResult(
        String uploadId,
        String rootId,
        String relPath,
        String fileName,
        long totalSize,
        int chunkSize,
        int chunkCount,
        List<Integer> uploaded,
        boolean skipped,
        boolean resumed,
        String fileId,
        String skippedReason) {

    /** 秒传命中 */
    public static final String SKIP_INSTANT = "INSTANT";

    /** 目标已存在、按策略跳过 */
    public static final String SKIP_EXISTING = "EXISTING";

    /** 不需要再传：会话都没有，直接给最终文件 */
    public static HugeInitResult done(String rootId, UploadedFile file, String reason) {
        return new HugeInitResult(null, rootId, file.getRelPath(), file.getFileName(),
                file.getSize(), 0, 0, List.of(), true, false, file.getFileId(), reason);
    }
}
