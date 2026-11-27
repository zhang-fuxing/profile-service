package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 管理台认证：支持 {@code X-Admin-Token} 请求头（脚本/接口调用）和登录后签发的会话 Cookie（浏览器页面）。
 *
 * <p>{@code gateway.admin-token} 为空时视为开发模式，不做认证；配置后所有管理 API 与页面都需要认证。</p>
 */
@Component
public class AdminAuthService {

    public static final String TOKEN_HEADER = "X-Admin-Token";

    public static final String SESSION_COOKIE = "GW_ADMIN_SESSION";

    public static final Duration SESSION_TTL = Duration.ofHours(12);

    private final GatewayProperties properties;

    private final SecureRandom random = new SecureRandom();

    private final Map<String, Instant> sessions = new ConcurrentHashMap<>();

    public AdminAuthService(GatewayProperties properties) {
        this.properties = properties;
    }

    /** 是否启用了认证（配置了非空 admin-token）。 */
    public boolean required() {
        String token = properties.getAdminToken();
        return token != null && !token.isBlank();
    }

    /** 校验请求头里的管理令牌；令牌未配置时直接通过。 */
    public void verifyToken(String token) {
        if (!required()) {
            return;
        }
        String expected = properties.getAdminToken();
        String actual = token == null ? "" : token;
        boolean matched = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            throw new GatewayException(401, "ADMIN_UNAUTHORIZED", "管理令牌缺失或不正确");
        }
    }

    /** 请求头令牌或有效会话 Cookie 任一通过即可。 */
    public boolean isAuthenticated(HttpServletRequest request) {
        if (!required()) {
            return true;
        }
        if (tokenMatches(request.getHeader(TOKEN_HEADER))) {
            return true;
        }
        String sessionId = sessionId(request);
        return sessionValid(sessionId);
    }

    /** 登录成功后创建会话，返回会话 ID；未启用认证时返回 null。 */
    public String createSession() {
        if (!required()) {
            return null;
        }
        cleanupExpired();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String sessionId = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.put(sessionId, Instant.now().plus(SESSION_TTL));
        return sessionId;
    }

    public boolean sessionValid(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        Instant expiresAt = sessions.get(sessionId);
        if (expiresAt == null) {
            return false;
        }
        if (expiresAt.isBefore(Instant.now())) {
            sessions.remove(sessionId);
            return false;
        }
        return true;
    }

    public void invalidate(String sessionId) {
        if (sessionId != null) {
            sessions.remove(sessionId);
        }
    }

    public String sessionId(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (SESSION_COOKIE.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private boolean tokenMatches(String token) {
        if (!required()) {
            return true;
        }
        if (token == null) {
            return false;
        }
        String expected = properties.getAdminToken();
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    private void cleanupExpired() {
        Instant now = Instant.now();
        sessions.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
    }
}
