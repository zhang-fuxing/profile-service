package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.model.AccessDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 端点级访问控制：IP 白名单、Basic Auth、令牌（请求头/查询参数/Cookie）。
 * 规则按顺序校验，任一不通过即拒绝；全部通过才进入正常的参数解析。
 */
@Component
public class EndpointAccessGuard {

    public void check(EndpointDefinition endpoint, HttpServletRequest request) {
        AccessDefinition access = endpoint.getAccess();
        if (access == null || !access.isConfigured()) {
            return;
        }
        if (!ipAllowed(access.allowIps(), request.getRemoteAddr())) {
            throw new GatewayException(403, "ACCESS_IP_FORBIDDEN", "当前来源 IP 不在端点白名单内");
        }
        if (access.hasBasic() && !basicValid(access, request)) {
            throw new GatewayException(401, "ACCESS_UNAUTHORIZED", "需要 Basic Auth 认证",
                    Map.of(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"gateway\""));
        }
        if (access.hasToken() && !tokenValid(access, request)) {
            throw new GatewayException(401, "ACCESS_UNAUTHORIZED", "端点访问令牌缺失或不正确");
        }
    }

    private boolean tokenValid(AccessDefinition access, HttpServletRequest request) {
        return constantTimeEquals(access.getToken(), tokenFrom(access, request));
    }

    private String tokenFrom(AccessDefinition access, HttpServletRequest request) {
        String value = request.getHeader(access.getHeader());
        if (value != null && !value.isBlank()) {
            return value.trim();
        }
        if (access.getQuery() != null && !access.getQuery().isBlank()) {
            String queryValue = request.getParameter(access.getQuery().trim());
            if (queryValue != null && !queryValue.isBlank()) {
                return queryValue.trim();
            }
        }
        if (access.getCookie() != null && !access.getCookie().isBlank()) {
            Cookie[] cookies = request.getCookies();
            if (cookies != null) {
                for (Cookie cookie : cookies) {
                    if (access.getCookie().trim().equals(cookie.getName())) {
                        return cookie.getValue();
                    }
                }
            }
        }
        return null;
    }

    private boolean basicValid(AccessDefinition access, HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.toLowerCase(Locale.ROOT).startsWith("basic ")) {
            return false;
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()),
                    StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon < 0) {
                return false;
            }
            String username = decoded.substring(0, colon);
            String password = decoded.substring(colon + 1);
            return constantTimeEquals(access.getBasicUsername(), username)
                    && constantTimeEquals(access.getBasicPassword(), password);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private boolean ipAllowed(List<String> patterns, String remoteAddress) {
        if (patterns == null || patterns.isEmpty()) {
            return true;
        }
        String address = remoteAddress == null ? "" : remoteAddress;
        for (String pattern : patterns) {
            if (pattern == null || pattern.isBlank()) {
                continue;
            }
            String normalized = pattern.trim();
            if ("*".equals(normalized)) {
                return true;
            }
            if (normalized.contains("*")) {
                String regex = normalized.replace(".", "\\.").replace("*", ".*");
                if (address.matches(regex)) {
                    return true;
                }
            } else if (address.equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
