package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 目录下的一个子项。
 *
 * <p>{@code fileId} 只在「存在已落定的文件记录」时才有值：目录、以及直接拷到磁盘、
 * 没经过本服务的文件都是 {@code null}。客户端拿它去下载、签名、删除；
 * 没有 id 的条目只能浏览，不能操作——这正好把「元数据与磁盘漂移」显式暴露出来，
 * 而不是等到点下载才报 404。</p>
 *
 * @param name         文件名或目录名
 * @param relPath      相对安全目录根的路径，正斜杠分隔
 * @param directory    是否目录
 * @param size         字节数，目录为 0
 * @param lastModified 最后修改时间，格式 yyyy-MM-dd HH:mm:ss
 * @param fileId       文件记录 id，可能为 null
 */
public record NodeView(String name, String relPath, boolean directory, long size, String lastModified,
                       String fileId) {
}
