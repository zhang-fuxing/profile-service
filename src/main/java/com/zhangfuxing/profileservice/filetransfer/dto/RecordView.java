package com.zhangfuxing.profileservice.filetransfer.dto;

import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 文件记录的运维视图（对应 {@code t_file_record} 一行）。
 *
 * <p>用途是「看得见库里有什么」，不是「给业务接口返回元数据」——所以带上了归属与来源，
 * 但不带 {@code pathHash} 这类纯内部索引字段，也不带实体的 id 主键。</p>
 *
 * @param fileId       对外文件 id
 * @param rootId       安全目录 id
 * @param relPath      相对路径
 * @param originalName 原始文件名
 * @param size         字节数
 * @param ext          扩展名
 * @param mimeType     内容类型
 * @param sha256       整文件哈希，未校验过为 null
 * @param sha256Verified 该哈希是否由服务端亲自算出（只有 true 的记录能当秒传源）
 * @param source       来源（上传入口，如 SINGLE / HUGE / INSTANT / ZIP）
 * @param clientIp     上传方地址
 * @param ownerSubject 配额主体
 * @param status       0 在用 / 1 回收站
 * @param createTime   创建时间
 * @param deleteTime   进回收站的时间，未删除为 null
 */
public record RecordView(String fileId, String rootId, String relPath, String originalName, long size,
                         String ext, String mimeType, String sha256, boolean sha256Verified, String source,
                         String clientIp, String ownerSubject, Integer status, String createTime,
                         String deleteTime, boolean verifyQueued) {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 实体转视图。
     *
     * @param record 文件记录
     * @return 视图对象
     */
    public static RecordView of(FileRecord record) {
        return of(record, false);
    }

    /**
     * 实体转视图，并标记「这次的重算已转入后台」。
     *
     * <p>超大文件同步算会顶到 HTTP 超时，接口先返回当前快照（{@code sha256Verified} 仍是旧值），
     * 让页面知道后台在跑、稍后刷新即可，而不是一直转圈。</p>
     *
     * @param record       文件记录
     * @param verifyQueued 是否已排入后台校验
     * @return 视图对象
     */
    public static RecordView of(FileRecord record, boolean verifyQueued) {
        return new RecordView(record.getFileId(), record.getRootId(), record.getRelPath(),
                record.getOriginalName(), record.getFileSize() == null ? 0L : record.getFileSize(),
                record.getExt(), record.getMimeType(), record.getSha256(),
                record.getSha256Verified() != null && record.getSha256Verified() == 1,
                record.getSource(), record.getClientIp(), record.getOwnerSubject(), record.getStatus(),
                format(record.getCreateTime()), format(record.getDeleteTime()), verifyQueued);
    }

    private static String format(LocalDateTime time) {
        return time == null ? null : TS.format(time);
    }
}
