package com.zhangfuxing.profileservice.filetransfer.dto;

import com.zhangfuxing.profileservice.filetransfer.entity.AuditLog;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 审计日志的运维视图（对应 {@code t_audit_log} 一行）。
 *
 * @param id         自增主键，前端用作行号兜底
 * @param createTime 发生时间
 * @param principal  调用方身份（密钥名 / signed-link / anonymous）
 * @param authMode   鉴权方式
 * @param action     动作类型，见 {@code AuditAction}
 * @param success    1 成功 / 0 失败
 * @param httpStatus HTTP 状态码
 * @param httpMethod 请求方法
 * @param uri        请求路径
 * @param relPath    涉及的文件相对路径
 * @param fileId     涉及的文件 id
 * @param clientIp   来源地址
 * @param costMs     耗时毫秒
 * @param message    附加信息（失败原因、CRC 不一致等）
 */
public record AuditView(Long id, String createTime, String principal, String authMode, String action,
                        Integer success, Integer httpStatus, String httpMethod, String uri, String relPath,
                        String fileId, String clientIp, Long costMs, String message) {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 实体转视图。
     *
     * @param log 审计日志
     * @return 视图对象
     */
    public static AuditView of(AuditLog log) {
        return new AuditView(log.getId(), log.getCreateTime() == null ? null : TS.format(log.getCreateTime()),
                log.getPrincipal(), log.getAuthMode(), log.getAction(), log.getSuccess(),
                log.getHttpStatus(), log.getHttpMethod(), log.getUri(), log.getRelPath(),
                log.getFileId(), log.getClientIp(), log.getCostMs(), log.getMessage());
    }
}
