package com.zhangfuxing.profileservice.filetransfer.dto;

import lombok.Builder;
import lombok.Data;

/**
 * 单个文件落盘后的结果。
 */
@Data
@Builder
public class UploadedFile {

    private String fileId;
    private String rootId;
    /** 相对安全目录的最终路径，同名改名后以这里为准 */
    private String relPath;
    private String fileName;
    private long size;
    private String sha256;
    private String mimeType;
    private String source;
    /** 冲突策略为 skip 且目标已存在时为 true，此时未写入任何内容 */
    private boolean skipped;
}
