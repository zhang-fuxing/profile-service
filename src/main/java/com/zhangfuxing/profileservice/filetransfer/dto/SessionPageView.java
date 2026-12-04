package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 会话列表的一页，附带「到底占了多少磁盘」的汇总。
 *
 * <p>为什么要把统计和分页放在同一个响应里：控制台上「在途 3 个 / 占用 12 GB / 其中空闲超
 * 30 分钟的 2 个 · 9 GB」这一行必须和下面的表格是同一时刻的数据，分成两个请求就会出现
 * 数字和行数对不上的情况。</p>
 *
 * <p>字节数按临时文件的实际落盘大小累加，不是会话申报的 totalSize——预分配的文件可能已经
 * 被手动删掉，按申报值算会虚高。</p>
 *
 * @param page          当前页会话
 * @param inFlightCount 上传中的会话数
 * @param inFlightBytes 上传中会话实际占用的字节数（临时文件大小之和）
 * @param staleCount    其中空闲超过阈值分钟数的会话数
 * @param staleBytes    这些空闲会话占用的字节数
 * @param staleMinutes  统计用的空闲阈值（分钟）
 */
public record SessionPageView(PageView<UploadSessionView> page, long inFlightCount, long inFlightBytes,
                              long staleCount, long staleBytes, int staleMinutes) {
}
