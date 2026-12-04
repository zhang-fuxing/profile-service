package com.zhangfuxing.profileservice.filetransfer.dto;

import java.util.Map;

/**
 * 余量视图：配额与磁盘两个口径一起给，调用方不必猜哪个先满。
 *
 * @param subject       本次查询对应的计量主体
 * @param subjectUsed   该主体已用字节（含在途分片会话）
 * @param subjectLimit  该主体额度，0 表示不限
 * @param globalUsed    全库已用字节
 * @param globalLimit   全局额度，0 表示不限
 * @param reservedBytes 已放行但未落库的预留量
 * @param remainingBytes 还可写入的字节数；不限时为 {@code Long.MAX_VALUE}
 * @param unlimited     是否不限
 * @param disk          各安全目录所在卷的可用空间与水位等级
 */
public record QuotaView(String subject, long subjectUsed, long subjectLimit,
                        long globalUsed, long globalLimit, long reservedBytes,
                        long remainingBytes, boolean unlimited, Map<String, Object> disk) {
}
