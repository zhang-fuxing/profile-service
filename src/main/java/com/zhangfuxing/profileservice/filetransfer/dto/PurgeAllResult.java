package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 清空回收站的结果。
 *
 * @param deleted 已物理清除的条数
 * @param failed  清除失败、仍留在回收站的条数（文件被占用等，下一轮可再试）
 * @param total   本次尝试处理的总条数
 */
public record PurgeAllResult(int deleted, int failed, int total) {
}
