package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.entity.AuditLog;
import com.zhangfuxing.profileservice.filetransfer.enums.AuditAction;
import com.zhangfuxing.profileservice.filetransfer.storage.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 审计拦截器。
 *
 * <p>只做一件事：请求处理完后把「谁、从哪、对哪个目录的哪个路径、做了什么、结果」写进 t_audit_log。
 * 业务代码不需要感知审计的存在，所以放在拦截器而不是每个 Controller 里手写。</p>
 *
 * <p>参数提取做了防爆处理：只有非二进制请求才读参数，避免给 octet-stream 的分片请求触发 body 解析。</p>
 */
@Slf4j
@Component
public class AuditInterceptor implements HandlerInterceptor {

    private static final String START_ATTR = "audit.startAt";

    /**
     * 业务侧可选的备注，写进审计的 {@code message}。
     *
     * <p>给那些「同一个接口、两种破坏力」的操作留痕用：比如物理删除既可能是从回收站清除，
     * 也可能是直接删在用文件，光看 URI 分不出来，业务代码知道真实情况就往这个属性里写一句。</p>
     */
    public static final String NOTE_ATTR = "audit.note";

    private static final Pattern FILE_ID_PATTERN = Pattern.compile("^/api/v1/files/([^/]+)");

    private static final Pattern ADMIN_VERIFY_PATTERN = Pattern.compile("^/api/v1/admin/records/([^/]+)/verify");

    private final AuditService auditService;

    private final ClientIpResolver clientIps;

    public AuditInterceptor(AuditService auditService, ClientIpResolver clientIps) {
        this.auditService = auditService;
        this.clientIps = clientIps;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        request.setAttribute(START_ATTR, System.nanoTime());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        if (!auditService.enabled()) {
            return;
        }
        String uri = RequestPaths.withinApp(request);
        // 管理端“查记录/查审计”以及查票据状态本身不写审计：否则每刷新一次页面就多出几条噪音
        if ("GET".equals(request.getMethod())
                && ("/api/v1/admin/records".equals(uri) || "/api/v1/admin/audits".equals(uri)
                || "/api/v1/auth/session".equals(uri))) {
            return;
        }
        String action = resolveAction(uri, request.getMethod());
        if (AuditAction.HUGE_CHUNK.name().equals(action) && auditService.skipChunk()) {
            return;
        }
        try {
            AuditContext context = extract(request, uri);
            AuthContext.Principal principal = AuthContext.of(request);

            AuditLog entity = new AuditLog();
            entity.setPrincipal(principal.name());
            entity.setAuthMode(principal.mode());
            entity.setClientIp(clientIps.resolve(request));
            entity.setHttpMethod(request.getMethod());
            // 记应用内路径，不记 context-path：换部署前缀不该让历史审计的查询条件失效
            entity.setUri(truncate(uri, 512));
            entity.setAction(action);
            entity.setRootId(truncate(context.rootId(), 32));
            entity.setRelPath(truncate(context.relPath(), 512));
            entity.setFileId(truncate(context.fileId(), 64));
            entity.setHttpStatus(response.getStatus());
            boolean success = ex == null && response.getStatus() < 400;
            entity.setSuccess(success ? 1 : 0);
            entity.setMessage(truncate(firstNonBlank(messageOf(ex, response.getStatus()), noteOf(request)), 512));
            entity.setCostMs(costMs(request));
            entity.setCreateTime(LocalDateTime.now());
            auditService.record(entity);
        } catch (Exception e) {
            // 审计的解析逻辑出错不影响响应，响应早已写出去了
            log.debug("审计解析失败 uri={} : {}", uri, e.getMessage());
        }
    }

    /**
     * 从请求里抽 rootId / relPath / fileId。
     *
     * @param request 当前请求
     * @param uri     应用内路径（已剥掉 context-path），正则按它匹配
     */
    private AuditContext extract(HttpServletRequest request, String uri) {
        String rootId = null;
        String relPath = null;
        if (canReadParameters(request)) {
            try {
                rootId = request.getParameter("rootId");
                relPath = firstNonBlank(request.getParameter("relPath"), request.getParameter("relativeDir"),
                        request.getParameter("path"));
            } catch (Exception e) {
                // multipart 已被消费或 body 不可读时忽略，位置信息留空
                log.debug("读取审计参数失败: {}", e.getMessage());
            }
        }
        Matcher matcher = FILE_ID_PATTERN.matcher(uri);
        String fileId = matcher.find() ? matcher.group(1) : null;
        if (fileId == null) {
            // 管理端重算校验：/api/v1/admin/records/{fileId}/verify
            Matcher verify = ADMIN_VERIFY_PATTERN.matcher(uri);
            fileId = verify.find() ? verify.group(1) : null;
        }
        return new AuditContext(rootId, relPath, fileId);
    }

    /**
     * octet-stream 的请求体是文件内容，读参数会触发无意义的解析，必须跳过。
     */
    private boolean canReadParameters(HttpServletRequest request) {
        String contentType = request.getContentType();
        return contentType == null || !contentType.toLowerCase().startsWith("application/octet-stream");
    }

    private String resolveAction(String uri, String method) {
        if (uri.startsWith("/api/v1/upload")) {
            if (uri.equals("/api/v1/upload/init")) {
                return AuditAction.HUGE_INIT.name();
            }
            if (uri.equals("/api/v1/upload/init-batch")) {
                return AuditAction.HUGE_INIT_BATCH.name();
            }
            if (uri.equals("/api/v1/upload/status-batch")) {
                return AuditAction.HUGE_STATUS_BATCH.name();
            }
            if (uri.equals("/api/v1/upload/one")) {
                return AuditAction.UPLOAD_ONE.name();
            }
            if (uri.endsWith("/complete")) {
                return AuditAction.HUGE_COMPLETE.name();
            }
            if (uri.contains("/chunk/")) {
                return AuditAction.HUGE_CHUNK.name();
            }
            return "DELETE".equals(method) ? AuditAction.HUGE_CANCEL.name() : AuditAction.HUGE_STATUS.name();
        }
        if (uri.startsWith("/api/v1/files/")) {
            // 批量删除必须先判：/files/delete-batch 不带 fileId，落到下面会被记成删单个文件的 FILE_DELETE
            if (uri.equals("/api/v1/files/delete-batch")) {
                return AuditAction.FILE_DELETE_BATCH.name();
            }
            // 清空回收站必须先判：/files/recycle 在 DELETE 下是批量清除，不是删单个文件
            if (uri.equals("/api/v1/files/recycle") && "DELETE".equals(method)) {
                return AuditAction.RECYCLE_CLEAR.name();
            }
            if (uri.endsWith("/download")) {
                return AuditAction.DOWNLOAD.name();
            }
            if (uri.endsWith("/link")) {
                return AuditAction.FILE_LINK.name();
            }
            if (uri.endsWith("/restore")) {
                return AuditAction.FILE_RESTORE.name();
            }
            if (uri.endsWith("/purge")) {
                return AuditAction.FILE_PURGE.name();
            }
            return "DELETE".equals(method) ? AuditAction.FILE_DELETE.name() : AuditAction.FILE_INFO.name();
        }
        if (uri.startsWith("/api/v1/storage/")) {
            if (uri.endsWith("/tree")) {
                return AuditAction.STORAGE_TREE.name();
            }
            if (uri.endsWith("/mkdir")) {
                return AuditAction.STORAGE_MKDIR.name();
            }
            if (uri.endsWith("/rmdir")) {
                return AuditAction.STORAGE_RMDIR.name();
            }
            return AuditAction.STORAGE_ROOT_LIST.name();
        }
        if (uri.startsWith("/api/v1/admin/records/orphans")) {
            // 扫描是只读动作，但同样值得留痕：谁在什么时候跑了全库扫描，运维排查磁盘异常时用得上
            return uri.endsWith("/purge")
                    ? AuditAction.RECORD_ORPHAN_PURGE.name()
                    : AuditAction.RECORD_ORPHAN_SCAN.name();
        }
        if (uri.startsWith("/api/v1/admin/records/") && uri.endsWith("/verify")) {
            return AuditAction.RECORD_VERIFY.name();
        }
        // 控制台取消上传会话与客户端主动 cancel 是同一件事，沿用 HUGE_CANCEL，
        // 事后按 action 统计「谁在取消会话」不用区分入口
        if (uri.startsWith("/api/v1/admin/sessions")) {
            return AuditAction.HUGE_CANCEL.name();
        }
        if (uri.startsWith("/api/v1/admin/keys")) {
            if (uri.endsWith("/rotate")) {
                return AuditAction.API_KEY_ROTATE.name();
            }
            if (uri.endsWith("/restore")) {
                return AuditAction.API_KEY_RESTORE.name();
            }
            if (uri.endsWith("/purge")) {
                return AuditAction.API_KEY_DELETE.name();
            }
            if (uri.endsWith("/session-type")) {
                return AuditAction.API_KEY_SESSION_TYPE.name();
            }
            return "DELETE".equals(method) ? AuditAction.API_KEY_REVOKE.name()
                    : ("POST".equals(method) ? AuditAction.API_KEY_CREATE.name() : AuditAction.OTHER.name());
        }
        if (uri.startsWith("/api/v1/auth/session") && !"GET".equals(method)) {
            return AuditAction.AUTH_SESSION.name();
        }
        return AuditAction.OTHER.name();
    }

    private String messageOf(Exception ex, int status) {
        if (ex != null) {
            return ex.getClass().getSimpleName() + ": " + ex.getMessage();
        }
        return status >= 400 ? "HTTP " + status : null;
    }

    /** 业务侧写给审计的备注，失败时让位给真实失败原因 */
    private String noteOf(HttpServletRequest request) {
        Object note = request.getAttribute(NOTE_ATTR);
        return note instanceof String text ? text : null;
    }

    private long costMs(HttpServletRequest request) {
        Object startAt = request.getAttribute(START_ATTR);
        if (startAt instanceof Long start) {
            return (System.nanoTime() - start) / 1_000_000;
        }
        return 0L;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * 一次请求里抽出来的定位信息。
     */
    private record AuditContext(String rootId, String relPath, String fileId) {
    }
}
