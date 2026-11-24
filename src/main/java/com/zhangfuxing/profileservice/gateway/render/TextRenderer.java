package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 纯文本响应，body 支持占位符。可用于 HTML、CSV、日志、健康页等场景。
 */
@Component
public class TextRenderer implements BodyRenderer {

    private final PlaceholderResolver placeholderResolver;

    public TextRenderer(PlaceholderResolver placeholderResolver) {
        this.placeholderResolver = placeholderResolver;
    }

    @Override
    public String type() {
        return "text";
    }

    @Override
    public String defaultContentType() {
        return "text/plain";
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        String text = placeholderResolver.render(definition.getBody(), context);
        response.getWriter().write(text == null ? "" : text);
    }
}
