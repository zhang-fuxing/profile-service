package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 结构化响应树（YAML 中的 json/xml 节点）的占位符渲染。
 *
 * <p>若字符串整体是一个占位符，保留其原始类型（数字保持为数字、数组保持为数组），
 * 否则按普通模板替换为字符串。</p>
 */
public final class TreeRenderer {

    private TreeRenderer() {
    }

    public static Object render(Object node, PlaceholderResolver resolver, GatewayRequestContext context) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), render(entry.getValue(), resolver, context));
            }
            return result;
        }
        if (node instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) {
                result.add(render(item, resolver, context));
            }
            return result;
        }
        if (node instanceof String text) {
            Optional<String> whole = PlaceholderResolver.wholeExpression(text);
            if (whole.isPresent()) {
                Object value = resolver.resolveExpression(whole.get(), context);
                if (value == null) {
                    return "";
                }
                if (value instanceof Number || value instanceof Boolean) {
                    return value;
                }
                if (value instanceof JsonNode jsonNode) {
                    if (jsonNode.isNull() || jsonNode.isMissingNode()) {
                        return null;
                    }
                    return jsonNode.isValueNode() ? jsonNode.asText() : jsonNode.toString();
                }
                if (value instanceof Map<?, ?> || value instanceof List<?>) {
                    return value;
                }
                return String.valueOf(value);
            }
            return resolver.render(text, context);
        }
        return node;
    }
}
