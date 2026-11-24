package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ProxyDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 代理透传：把请求转发到真实上游，原样返回状态码、Content-Type 与响应体。
 *
 * <p>只透传显式声明的请求头（Content-Type 与 Accept 始终透传），避免把 Host、
 * Content-Length 等逐跳头带过去。上游不可达时返回 502。</p>
 */
@Component
public class ProxyRenderer implements BodyRenderer {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final PlaceholderResolver placeholderResolver;

    public ProxyRenderer(PlaceholderResolver placeholderResolver) {
        this.placeholderResolver = placeholderResolver;
    }

    @Override
    public String type() {
        return "proxy";
    }

    @Override
    public String defaultContentType() {
        return null;
    }

    @Override
    public boolean textual() {
        return false;
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        ProxyDefinition proxy = definition.getProxy();
        if (proxy == null || proxy.getBaseUrl() == null || proxy.getBaseUrl().isBlank()) {
            throw new GatewayException(500, "INVALID_PROXY", "proxy 响应缺少 base-url");
        }
        String base = placeholderResolver.render(proxy.getBaseUrl().trim(), context);
        String target = targetPath(proxy, context);
        URI uri;
        try {
            uri = URI.create(join(base, target));
        } catch (IllegalArgumentException ex) {
            throw new GatewayException(500, "INVALID_PROXY", "代理地址非法: " + base + target);
        }

        HttpServletRequest request = context.request();
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(Math.max(200, proxy.getTimeoutMs())));
        HttpRequest.BodyPublisher publisher = context.rawBody() == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(context.rawBody());
        builder.method(request.getMethod(), publisher);

        String contentType = request.getContentType();
        if (contentType != null && !contentType.isBlank()) {
            builder.header("Content-Type", contentType);
        }
        String accept = request.getHeader("Accept");
        if (accept != null && !accept.isBlank()) {
            builder.header("Accept", accept);
        }
        for (String header : proxy.getForwardHeaders()) {
            String value = request.getHeader(header);
            if (value != null) {
                builder.header(header, value);
            }
        }

        HttpResponse<byte[]> upstream;
        try {
            upstream = CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new GatewayException(502, "PROXY_ERROR", "代理请求被中断", ex);
        } catch (Exception ex) {
            throw new GatewayException(502, "PROXY_ERROR",
                    "上游不可达: " + uri + " (" + ex.getMessage() + ")", ex);
        }

        response.setStatus(upstream.statusCode());
        upstream.headers().firstValue("Content-Type").ifPresent(response::setContentType);
        upstream.headers().firstValue("Content-Disposition")
                .ifPresent(value -> response.setHeader("Content-Disposition", value));
        upstream.headers().firstValue("Cache-Control")
                .ifPresent(value -> response.setHeader("Cache-Control", value));
        response.getOutputStream().write(upstream.body());
    }

    private String targetPath(ProxyDefinition proxy, GatewayRequestContext context) {
        HttpServletRequest request = context.request();
        String path = proxy.getPath();
        if (path == null || path.isBlank()) {
            path = request.getRequestURI();
        } else {
            path = placeholderResolver.render(path, context);
        }
        String query = request.getQueryString();
        if (proxy.isForwardQuery() && query != null && !query.isBlank()) {
            path = path + (path.contains("?") ? "&" : "?") + query;
        }
        return path;
    }

    private String join(String base, String path) {
        if (base.endsWith("/") && path.startsWith("/")) {
            return base.substring(0, base.length() - 1) + path;
        }
        if (!base.endsWith("/") && !path.startsWith("/")) {
            return base + "/" + path;
        }
        return base + path;
    }
}
