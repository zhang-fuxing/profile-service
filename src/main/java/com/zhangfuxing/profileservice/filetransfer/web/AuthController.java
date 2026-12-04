package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 会话票据接口：把长期 API Key 换成短期 HttpOnly Cookie。
 *
 * <p>换票必须先用 Key 证明一次身份，之后浏览器只持票据——票据 JS 读不到、30 分钟过期，
 * 页面因此不需要把 Key 写进 localStorage。脚本与 CI 继续直接用 {@code X-API-Key}，不受影响。</p>
 *
 * @author kingshine
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final SessionTicketService tickets;

    public AuthController(SessionTicketService tickets) {
        this.tickets = tickets;
    }

    /**
     * 换票 / 续期。
     *
     * <p>带 {@code X-API-Key} 是首次换票；带有效票据 Cookie 则是续期（页面在票据快到期时静默调用）。
     * 返回值里不放票据本身，它只走 Set-Cookie。</p>
     */
    @PostMapping("/session")
    public ApiResult<Map<String, Object>> create(HttpServletRequest request, HttpServletResponse response) {
        AuthContext.Principal principal = AuthContext.of(request);
        if ("NONE".equals(principal.mode()) || "SIGNED".equals(principal.mode())) {
            throw new BizException(40100, "需要先通过 API Key 或有效票据认证");
        }
        SessionTicketService.Ticket ticket = tickets.issue(principal.name(), principal.admin(), principal.sessionType());
        writeCookie(request, response, tickets.encode(ticket), ticket.ttlSeconds());
        return ApiResult.ok(describe(principal, ticket.expiresAt(), ticket.ttlSecondsLeft()));
    }

    /**
     * 查询当前票据状态。页面打开时用它判断「还需要不要填 Key」。
     */
    @GetMapping("/session")
    public ApiResult<Map<String, Object>> status(HttpServletRequest request) {
        AuthContext.Principal principal = AuthContext.of(request);
        if ("NONE".equals(principal.mode()) || "SIGNED".equals(principal.mode())) {
            throw new BizException(40100, "没有有效会话");
        }
        Object expiresAt = request.getAttribute(AuthFilter.ATTR_SESSION_EXPIRES);
        long exp = expiresAt instanceof Long value ? value : 0L;
        long left = exp == 0 ? -1 : Math.max(0, exp - java.time.Instant.now().getEpochSecond());
        return ApiResult.ok(describe(principal, exp, left));
    }

    /**
     * 退出：把 Cookie 置空。票据无状态，服务端没有可删的记录，靠客户端丢弃。
     */
    @DeleteMapping("/session")
    public ApiResult<Void> destroy(HttpServletRequest request, HttpServletResponse response) {
        writeCookie(request, response, "", 0);
        return ApiResult.ok(null);
    }

    private Map<String, Object> describe(AuthContext.Principal principal, long expiresAt, long ttlSecondsLeft) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("principal", principal.name());
        data.put("admin", principal.admin());
        data.put("sessionType", principal.sessionType().name());
        data.put("expiresAt", expiresAt);
        data.put("ttlSeconds", ttlSecondsLeft);
        return data;
    }

    /**
     * SameSite=Strict：跨站请求根本带不上这个 Cookie，CSRF 的第一道闸。
     * Secure 默认为「请求是否 https」，反代终结 TLS 时可配置强制开启。
     *
     * <p>Max-Age 必须跟票据自身的 TTL 走：长会话票据若配一个 30 分钟的 Cookie，
     * 浏览器会先把它删掉，长会话就白设了。</p>
     */
    private void writeCookie(HttpServletRequest request, HttpServletResponse response, String value, long ttlSeconds) {
        boolean secure = tickets.cookieSecure() || request.isSecure();
        response.addHeader(HttpHeaders.SET_COOKIE,
                tickets.buildCookie(value, secure, ttlSeconds, RequestPaths.cookiePath(request)).toString());
    }
}
