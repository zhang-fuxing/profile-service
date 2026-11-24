package com.zhangfuxing.profileservice.gateway.request;

/**
 * 一次 multipart 上传中的文件：保留原始文件名、Content-Type、字节数与内容，
 * 供占位符 {@code ${file.<name>.filename|size|content-type|base64}} 使用。
 */
public record UploadedFile(String filename, String contentType, long size, byte[] content) {
}
