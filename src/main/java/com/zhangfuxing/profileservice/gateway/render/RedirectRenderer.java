package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 重定向响应：location 支持占位符，状态码可配 301/302/303/307/308，默认 302。
 */
@Component
public class RedirectRenderer implements BodyRenderer {

    private final PlaceholderResolver placeholderResolver;

    public RedirectRenderer(PlaceholderResolver placeholderResolver) {
        this.placeholderResolver = placeholderResolver;
    }

    @Override
    public String type() {
        return "redirect";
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
        if (definition.getLocation() == null || definition.getLocation().isBlank()) {
            throw new GatewayException(500, "INVALID_REDIRECT_RESPONSE", "重定向响应缺少 location");
        }
        String location = placeholderResolver.render(definition.getLocation(), context);
        int status = definition.effectiveStatus();
        if (status < 300 || status > 399) {
            throw new GatewayException(500, "INVALID_REDIRECT_STATUS",
                    "重定向响应状态码必须在 3xx，当前为 " + status);
        }
        response.setStatus(status);
        response.setHeader("Location", location);
        response.setContentType("text/plain;charset=UTF-8");
        response.getWriter().write("Redirecting to " + location);
    }
}
