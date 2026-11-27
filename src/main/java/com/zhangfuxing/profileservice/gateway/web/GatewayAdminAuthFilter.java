package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 管理端点统一认证。页面、登录、探活放行，其余管理 API 要求
 * {@code X-Admin-Token} 或登录后的会话 Cookie。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class GatewayAdminAuthFilter extends OncePerRequestFilter {

    private final GatewayProperties properties;

    private final AdminAuthService authService;

    private final GatewayErrorWriter errorWriter;

    public GatewayAdminAuthFilter(GatewayProperties properties,
                                  AdminAuthService authService,
                                  GatewayErrorWriter errorWriter) {
        this.properties = properties;
        this.authService = authService;
        this.errorWriter = errorWriter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.isAdminEnabled()) {
            return true;
        }
        String path = path(request);
        String adminPath = properties.getAdminPath();
        return !path.equals(adminPath) && !path.startsWith(adminPath + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = path(request);
        String adminPath = properties.getAdminPath();
        String relative = path.length() <= adminPath.length()
                ? "" : path.substring(adminPath.length());

        if (relative.isEmpty() || relative.equals("/")
                || relative.equals("/login") || relative.equals("/session")
                || relative.equals("/health")
                || relative.equals("/ui") || relative.startsWith("/ui/")) {
            filterChain.doFilter(request, response);
            return;
        }

        if (!authService.required() || authService.isAuthenticated(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        errorWriter.write(request, response,
                new GatewayException(401, "ADMIN_UNAUTHORIZED", "管理令牌缺失或不正确"));
    }

    private String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }
}
