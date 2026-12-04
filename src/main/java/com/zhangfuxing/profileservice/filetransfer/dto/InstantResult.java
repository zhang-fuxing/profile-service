package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 秒传结果。
 *
 * @param hit      是否命中已有文件
 * @param strategy LINK 硬链接 / COPY 复制 / SKIP 已存在被跳过 / NONE 未命中
 * @param file     命中时生成的新文件记录
 * @param message  未命中的原因
 */
public record InstantResult(boolean hit, String strategy, UploadedFile file, String message) {

    public static InstantResult miss(String message) {
        return new InstantResult(false, "NONE", null, message);
    }
}
