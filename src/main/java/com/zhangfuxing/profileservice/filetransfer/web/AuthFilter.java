package com.zhangfuxing.profileservice.filetransfer.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.entity.AuditLog;
import com.zhangfuxing.profileservice.filetransfer.enums.AuditAction;
import com.zhangfuxing.profileservice.filetransfer.storage.ApiKeyService;
import com.zhangfuxing.profileservice.filetransfer.storage.AuditService;
import com.zhangfuxing.profileservice.filetransfer.storage.FileLinkService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 接口鉴权过滤器。
 *
 * <p>三种放行方式，按优先级：</p>
 * <ol>
 *   <li>白名单路径（静态页、健康检查）——不需要任何凭据</li>
 *   <li>下载路径带合法签名——用于把链接发给没有 API Key 的人，签名本身有时效</li>
 *   <li>{@code X-API-Key} 或 {@code Authorization: Bearer} 命中配置的密钥</li>
 * </ol>
 *
 * <p>放在过滤器而不是拦截器，是因为它必须在任何表单/Multipart 解析之前完成，
 * 未认证的请求连请求体都不该被读。</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthFilter extends OncePerRequestFilter {

    /** 形如 /api/v1/files/{fileId}/download */
    private static final Pattern DOWNLOAD_PATTERN = Pattern.compile("^/api/v1/files/([^/]+)/download$");

    /** 控制台页面与静态资源，只放行根路径下的常见前端文件 */
    private static final Pattern STATIC_PATTERN =
            Pattern.compile("^/[^/]+\\.(html|css|js|ico|png|svg|jpg|jpeg|woff2?)$");

    /** 前端构建产物的资源目录（Vite 的 assets/，以及托管的 SDK），允许子目录 */
    private static final String ASSET_PREFIX = "/assets/";

    /** 票据过期时间写在请求属性里，供 /api/v1/auth/session 回读 */
    static final String ATTR_SESSION_EXPIRES = "auth.session.expiresAt";

    private final FileStorageProperties properties;
    private final FileLinkService linkService;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final SessionTicketService sessionTickets;
    private final ApiKeyService apiKeys;
    private final ClientIpResolver clientIps;

    public AuthFilter(FileStorageProperties properties, FileLinkService linkService, ObjectMapper objectMapper,
                      AuditService auditService, SessionTicketService sessionTickets, ApiKeyService apiKeys,
                      ClientIpResolver clientIps) {
        this.properties = properties;
        this.linkService = linkService;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.sessionTickets = sessionTickets;
        this.apiKeys = apiKeys;
        this.clientIps = clientIps;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = RequestPaths.withinApp(request);
        try {
            if (!properties.getAuth().isEnabled()) {
                AuthContext.bind(request, "anonymous", "NONE", false);
                chain.doFilter(request, response);
                return;
            }
            if (isAnonymous(path)) {
                AuthContext.bind(request, "anonymous", "NONE", false);
                chain.doFilter(request, response);
                return;
            }
            if (trySignedLink(request, path)) {
                chain.doFilter(request, response);
                return;
            }
            ApiKeyService.Identity identity = resolveIdentity(request);
            if (identity != null) {
                // 审计里区分「配置文件里的 Key」和「库里签发的 Key」，排查时能一眼看出是谁发的
                AuthContext.bind(request, identity.name(), identity.authMode(), identity.admin(), identity.sessionType());
                chain.doFilter(request, response);
                return;
            }
            if (trySessionTicket(request, response)) {
                // 票据放 Cookie 会自动随请求发出，必须自己补 CSRF 拦截
                if (isUnsafeMethod(request.getMethod()) && isCrossSite(request)) {
                    rejectCrossSite(request, response, path);
                    return;
                }
                chain.doFilter(request, response);
                return;
            }
            reject(request, response, path);
        } finally {
            AuthContext.clear();
        }
    }

    private boolean isAnonymous(String path) {
        List<String> anonymousPaths = properties.getAuth().getAnonymousPaths();
        if (anonymousPaths.contains(path)) {
            return true;
        }
        // 接口与执行器端点一律需要凭据，避免 /actuator/env 之类被匿名读到
        if (path.startsWith("/api/") || path.startsWith("/actuator/")) {
            return false;
        }
        // 控制台页面及其静态资源：页面自己的 JS/CSS 要在登录前就能下载
        if (path.indexOf("..") >= 0) {
            return false;
        }
        if (path.startsWith(ASSET_PREFIX)) {
            return true;
        }
        return STATIC_PATTERN.matcher(path).matches();
    }

    private boolean trySignedLink(HttpServletRequest request, String path) {
        Matcher matcher = DOWNLOAD_PATTERN.matcher(path);
        if (!matcher.matches()) {
            return false;
        }
        String fileId = matcher.group(1);
        Long expires = parseLong(request.getParameter("expires"));
        String signature = request.getParameter("signature");
        if (!linkService.verify(fileId, expires, signature)) {
            return false;
        }
        AuthContext.bind(request, "signed-link", "SIGNED", false);
        return true;
    }

    /**
     * 从请求头取凭据并解析身份。
     *
     * <p>配置里的 Key 走内存匹配，库里的 Key 走 SHA-256 + 唯一索引；
     * 对调用方来说两者没有任何区别，都是同一个请求头。</p>
     *
     * @param request 请求
     * @return 身份，凭据缺失或无效时返回 null
     */
    private ApiKeyService.Identity resolveIdentity(HttpServletRequest request) {
        String key = request.getHeader("X-API-Key");
        if (!StringUtils.hasText(key)) {
            String authorization = request.getHeader("Authorization");
            if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
                key = authorization.substring(7).trim();
            }
        }
        if (!StringUtils.hasText(key)) {
            return null;
        }
        return apiKeys.resolve(key).orElse(null);
    }

    /**
     * 会话票据（HttpOnly Cookie）。票据里的主体必须在当前配置里仍然存在，
     * 于是「删掉某个密钥」就等于吊销它签出的全部票据，不用等过期。
     *
     * <p>命中后按「剩余不足一半就换新」滑动续期：长上传每个分片都带 Cookie，
     * 只要请求还在流动票据就不会在任务中途失效。</p>
     *
     * <p>另外两种情况也立刻重签：票据的 ttl 与主体当前档位对不上（管理员改了档位、
     * 或者部署方改了配置）。否则改完要等旧票据自然过期才生效，运维会以为没改成功。</p>
     */
    private boolean trySessionTicket(HttpServletRequest request, HttpServletResponse response) {
        String token = readCookie(request, sessionTickets.cookieName());
        if (!StringUtils.hasText(token)) {
            return false;
        }
        return sessionTickets.decode(token)
                .map(ticket -> {
                    // 主体必须仍然有效：配置里删掉、库里停用或过期，都等于吊销它签出的全部票据
                    ApiKeyService.Identity identity = apiKeys.byName(ticket.principal()).orElse(null);
                    if (identity == null) {
                        log.warn("票据主体 {} 已失效（配置删除或密钥停用），按未认证处理", ticket.principal());
                        return false;
                    }
                    AuthContext.bind(request, identity.name(), "SESSION", identity.admin(), identity.sessionType());
                    long expiresAt = ticket.expiresAt();
                    long expectedTtl = sessionTickets.ttlSecondsOf(identity.sessionType());
                    if (sessionTickets.shouldRenew(ticket) || ticket.ttlSeconds() != expectedTtl) {
                        SessionTicketService.Ticket renewed =
                                sessionTickets.issue(identity.name(), identity.admin(), identity.sessionType());
                        response.addHeader(HttpHeaders.SET_COOKIE,
                                sessionTickets.buildCookie(sessionTickets.encode(renewed), isSecure(request),
                                        renewed.ttlSeconds(), RequestPaths.cookiePath(request)).toString());
                        expiresAt = renewed.expiresAt();
                    }
                    request.setAttribute(ATTR_SESSION_EXPIRES, expiresAt);
                    return true;
                })
                .orElse(false);
    }

    private boolean isSecure(HttpServletRequest request) {
        return sessionTickets.cookieSecure() || request.isSecure();
    }

    private String readCookie(HttpServletRequest request, String name) {
        jakarta.servlet.http.Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (jakarta.servlet.http.Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private boolean isUnsafeMethod(String method) {
        return !("GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method));
    }

    /**
     * 跨站判定只看 Origin 头里的主机名。SameSite=Strict 已经挡住绝大多数场景，
     * 这里补的是「同站不同子域」以及老浏览器不发 SameSite 的情况。
     */
    private boolean isCrossSite(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (!StringUtils.hasText(origin)) {
            // 非浏览器客户端（curl）不会带 Origin，交给 SameSite 与 Key 校验兜底
            return false;
        }
        try {
            String host = java.net.URI.create(origin).getHost();
            return host == null || !host.equalsIgnoreCase(request.getServerName());
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private void rejectCrossSite(HttpServletRequest request, HttpServletResponse response, String path)
            throws IOException {
        log.warn("拒绝跨站请求 {} {} origin={}", request.getMethod(), path, request.getHeader("Origin"));
        recordRejection(request, path, "跨站请求被拒绝（会话票据只接受同源请求）",
                HttpServletResponse.SC_FORBIDDEN, AuthContext.of(request).name());
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(
                ApiResult.fail(40303, "跨站请求被拒绝：会话票据只接受同源请求")));
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, String path)
            throws IOException {
        log.warn("拒绝未认证请求 {} {} from {}", request.getMethod(), path, clientIps.resolve(request));
        String message = "缺少或错误的凭据：请携带 X-API-Key，或先换取会话票据";
        recordRejection(request, path, message, HttpServletResponse.SC_UNAUTHORIZED, null);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(ApiResult.fail(40100, message)));
    }

    /**
     * 鉴权失败发生在过滤器里，请求到不了审计拦截器，这里单独记一条。
     * 「谁在撞门」恰恰是审计最该留下的痕迹。
     *
     * @param principal 已知主体（跨站请求时票据里的名字），未知传 null
     */
    private void recordRejection(HttpServletRequest request, String path, String message, int status,
                                 String principal) {
        if (!auditService.enabled()) {
            return;
        }
        try {
            AuditLog entity = new AuditLog();
            if (principal != null) {
                entity.setPrincipal(principal);
                // 已知主体说明票据是有效的，只是被同源策略拦下，认证方式照实记
                entity.setAuthMode(AuthContext.of(request).mode());
            } else {
                entity.setPrincipal(StringUtils.hasText(request.getHeader("X-API-Key"))
                        ? "unknown-key" : "anonymous");
                entity.setAuthMode("NONE");
            }
            entity.setClientIp(clientIps.resolve(request));
            entity.setHttpMethod(request.getMethod());
            entity.setUri(path.length() <= 512 ? path : path.substring(0, 512));
            entity.setAction(AuditAction.AUTH_REJECT.name());
            entity.setSuccess(0);
            entity.setHttpStatus(status);
            entity.setMessage(message.length() <= 512 ? message : message.substring(0, 512));
            entity.setCostMs(0L);
            entity.setCreateTime(LocalDateTime.now());
            auditService.record(entity);
        } catch (Exception e) {
            log.debug("记录鉴权失败日志出错: {}", e.getMessage());
        }
    }

    private Long parseLong(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}


