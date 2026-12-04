package com.zhangfuxing.profileservice.filetransfer.dto;

import com.zhangfuxing.profileservice.filetransfer.entity.UploadSession;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 上传会话的运维视图（对应 {@code t_upload_session} 一行）。
 *
 * <p>这个视图的存在理由是「临时文件在文件列表里看不见」：分片上传会在目标目录里
 * 预分配一个 {@code .xxx.uploading}，它占着等于整个文件大小的空间，却不是
 * {@code t_file_record} 里的记录，所以文件页和回收站都管不到它。只有会话视图能把它暴露出来。</p>
 *
 * <p>会话表里只有「还在传」的会话，所以这里没有状态字段：一行必然在进行中，
 * 运维要看的是「多久没动了、临时文件还在不在」。</p>
 *
 * <p>不带 {@code pathHash} 与实体主键：前者是内部索引，后者对客户端没有意义。</p>
 *
 * @param uploadId      会话 id（取消时用）
 * @param rootId        安全目录 id
 * @param relPath       目标相对路径
 * @param fileName      文件名
 * @param totalSize     文件总大小，也是临时文件预分配的大小
 * @param chunkSize     分片大小
 * @param chunkCount    分片总数
 * @param uploadedCount 已落盘分片数
 * @param clientIp      上传方地址
 * @param ownerSubject  配额主体
 * @param createTime    创建时间
 * @param updateTime    最后活动时间（分片写入会刷新）
 * @param idleSeconds   距最后活动过了多少秒，用来判断会话是不是已经没人管了
 * @param tempExists    临时文件当前是否真的在磁盘上
 * @param tempBytes     临时文件实际占用的字节数；文件不存在为 0
 */
public record UploadSessionView(String uploadId, String rootId, String relPath, String fileName,
                                long totalSize, int chunkSize, int chunkCount, int uploadedCount,
                                String clientIp, String ownerSubject,
                                String createTime, String updateTime, long idleSeconds,
                                boolean tempExists, long tempBytes) {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 实体转视图。
     *
     * @param session     会话
     * @param tempExists  临时文件是否存在
     * @param tempBytes   临时文件大小
     * @param now         当前时间，用于算空闲时长
     * @return 视图对象
     */
    public static UploadSessionView of(UploadSession session, boolean tempExists, long tempBytes,
                                       LocalDateTime now) {
        LocalDateTime update = session.getUpdateTime();
        long idle = update == null ? 0L : Math.max(0L, Duration.between(update, now).getSeconds());
        return new UploadSessionView(session.getUploadId(), session.getRootId(), session.getRelPath(),
                session.getFileName(), session.getTotalSize() == null ? 0L : session.getTotalSize(),
                session.getChunkSize() == null ? 0 : session.getChunkSize(),
                session.getChunkCount() == null ? 0 : session.getChunkCount(),
                session.getUploadedCount() == null ? 0 : session.getUploadedCount(),
                session.getClientIp(), session.getOwnerSubject(),
                format(session.getCreateTime()), format(update), idle, tempExists, tempBytes);
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : TS.format(time);
    }
}
