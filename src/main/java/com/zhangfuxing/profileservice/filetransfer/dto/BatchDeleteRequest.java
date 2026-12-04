package com.zhangfuxing.profileservice.filetransfer.dto;

import java.util.List;

/**
 * 批量删除请求体。
 *
 * @param fileIds 要删除的文件 id 列表，单次上限 1000 条
 */
public record BatchDeleteRequest(List<String> fileIds) {
}
