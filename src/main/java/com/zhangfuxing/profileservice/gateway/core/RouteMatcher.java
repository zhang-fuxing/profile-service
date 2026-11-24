package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 路由匹配器。匹配顺序：路径 → 方法 → 请求 Content-Type → Accept。
 *
 * <p>匹配失败时抛出带语义状态码的异常，由统一异常处理器输出结构化错误：
 * 405（方法不允许，带 Allow 头）、415（请求体类型不支持）、406（无法产生期望的响应类型）。</p>
 */
@Component
public class RouteMatcher {

    private final GatewayRegistry registry;

    private final GatewayProperties properties;

    public RouteMatcher(GatewayRegistry registry, GatewayProperties properties) {
        this.registry = registry;
        this.properties = properties;
    }

    public RouteMatch match(HttpServletRequest request) {
        String path = requestPath(request);
        List<Route> pathMatches = new ArrayList<>();
        for (Route route : registry.routes()) {
            if (route.matchesPath(path)) {
                pathMatches.add(route);
            }
        }
        if (pathMatches.isEmpty()) {
            return null;
        }

        String method = request.getMethod() == null ? "GET" : request.getMethod().toUpperCase(Locale.ROOT);
        List<Route> methodMatches = new ArrayList<>();
        for (Route route : pathMatches) {
            if (route.allowsMethod(method)) {
                methodMatches.add(route);
            }
        }
        if (methodMatches.isEmpty()) {
            Set<String> allowed = new LinkedHashSet<>();
            for (Route route : pathMatches) {
                allowed.addAll(route.methods());
                if (route.methods().contains("GET")) {
                    allowed.add("HEAD");
                }
            }
            throw new GatewayException(405, "METHOD_NOT_ALLOWED",
                    "接口不支持 " + method + " 方法",
                    Map.of("Allow", String.join(", ", allowed)));
        }

        boolean hasBody = hasBody(request);
        MediaType contentType = parseContentType(request);
        List<Route> contentMatches = new ArrayList<>();
        for (Route route : methodMatches) {
            if (!hasBody || route.acceptsContentType(contentType)) {
                contentMatches.add(route);
            }
        }
        if (contentMatches.isEmpty()) {
            Set<String> accepts = new LinkedHashSet<>();
            methodMatches.forEach(route -> route.consumes().forEach(type -> accepts.add(type.toString())));
            Map<String, String> headers = accepts.isEmpty()
                    ? Map.of()
                    : Map.of(HttpHeaders.ACCEPT, String.join(", ", accepts));
            throw new GatewayException(415, "UNSUPPORTED_MEDIA_TYPE",
                    "不支持的请求 Content-Type: " + (contentType == null ? "(缺失)" : contentType),
                    headers);
        }

        List<Route> accepted = contentMatches;
        if (properties.isStrictContentNegotiation()) {
            List<MediaType> acceptTypes = parseAccept(request);
            if (acceptTypes != null) {
                accepted = new ArrayList<>();
                for (Route route : contentMatches) {
                    boolean matched = acceptTypes.stream()
                            .anyMatch(acceptedType -> acceptedType.getQualityValue() > 0
                                    && route.producesCompatibleWith(acceptedType));
                    if (matched) {
                        accepted.add(route);
                    }
                }
                if (accepted.isEmpty()) {
                    throw new GatewayException(406, "NOT_ACCEPTABLE",
                            "无法产生与 Accept 匹配的响应: " + request.getHeader(HttpHeaders.ACCEPT));
                }
            }
        }

        Route route = accepted.get(0);
        return new RouteMatch(route, route.extractVariables(path));
    }

    private String requestPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        return uri.isEmpty() ? "/" : uri;
    }

    private boolean hasBody(HttpServletRequest request) {
        if (request.getContentLengthLong() > 0) {
            return true;
        }
        String transferEncoding = request.getHeader(HttpHeaders.TRANSFER_ENCODING);
        return transferEncoding != null && !transferEncoding.isBlank();
    }

    private MediaType parseContentType(HttpServletRequest request) {
        String value = request.getContentType();
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return MediaType.parseMediaType(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private List<MediaType> parseAccept(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.ACCEPT);
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            return MediaType.parseMediaTypes(header);
        } catch (Exception ex) {
            return List.of(MediaType.ALL);
        }
    }
}
