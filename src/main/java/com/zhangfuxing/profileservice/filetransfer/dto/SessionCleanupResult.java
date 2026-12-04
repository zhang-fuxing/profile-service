package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 取消上传会话的结果。
 *
 * <p>{@code skipped} 单独给出来，是因为「点取消」和「真的取消成功」不是一回事：会话可能在这期间
 * 已经被客户端 complete 掉了、或者被清理任务标记过期。抢不到就跳过，而不是报错——
 * 控制台刷新一下看到最新状态就够了。</p>
 *
 * @param cancelled  实际取消的会话数（单个取消时 0 或 1）
 * @param skipped    因为状态已不是「上传中」而跳过的会话数
 * @param bytesFreed 随之释放的临时文件字节数
 */
public record SessionCleanupResult(int cancelled, int skipped, long bytesFreed) {
}
