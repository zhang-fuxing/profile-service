package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * JSON 响应：结构化 json 节点优先，其次 body 模板；写出前做一次语法校验，避免把坏 JSON 交给调用方。
 */
@Component
public class JsonRenderer implements BodyRenderer {

    private final PlaceholderResolver placeholderResolver;

    private final TemplateRenderer templateRenderer;

    private final ObjectMapper objectMapper;

    public JsonRenderer(PlaceholderResolver placeholderResolver,
                        TemplateRenderer templateRenderer,
                        ObjectMapper objectMapper) {
        this.placeholderResolver = placeholderResolver;
        this.templateRenderer = templateRenderer;
        this.objectMapper = objectMapper;
    }

    @Override
    public String type() {
        return "json";
    }

    @Override
    public String defaultContentType() {
        return "application/json";
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        String text;
        if (definition.getJson() != null) {
            Object tree = TreeRenderer.render(definition.getJson(), placeholderResolver, context);
            try {
                text = objectMapper.writeValueAsString(tree);
            } catch (Exception ex) {
                throw new GatewayException(500, "RESPONSE_SERIALIZE_FAILED",
                        "JSON 响应序列化失败: " + ex.getMessage(), ex);
            }
        } else {
            text = templateRenderer.render(definition, context);
        }
        if (text == null || text.isBlank()) {
            text = "{}";
        }
        try {
            JsonNode node = objectMapper.readTree(text);
            if (definition.isPretty()) {
                text = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node);
            }
        } catch (Exception ex) {
            throw new GatewayException(500, "INVALID_JSON_RESPONSE",
                    "响应模板不是合法 JSON: " + ex.getMessage(), ex);
        }
        response.getWriter().write(text);
    }
}
