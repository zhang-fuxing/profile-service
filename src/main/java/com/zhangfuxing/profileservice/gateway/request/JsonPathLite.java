package com.zhangfuxing.profileservice.gateway.request;

import tools.jackson.databind.JsonNode;

/**
 * 轻量 JSON 路径读取，支持 {@code user.name}、{@code items[0].sku}、{@code /user/name} 三种写法。
 * 不引入额外表达式引擎，避免配置面过宽。
 */
public final class JsonPathLite {

    private JsonPathLite() {
    }

    public static JsonNode find(JsonNode root, String expression) {
        if (root == null || root.isNull() || expression == null || expression.isBlank()) {
            return null;
        }
        String expr = expression.trim();
        if (expr.startsWith("/")) {
            JsonNode node = root.at(expr);
            return node == null || node.isMissingNode() ? null : node;
        }
        JsonNode node = root;
        String normalized = expr.replace("[", ".[");
        for (String token : normalized.split("\\.")) {
            if (token.isEmpty()) {
                continue;
            }
            if (token.startsWith("[") && token.endsWith("]")) {
                String index = token.substring(1, token.length() - 1).trim();
                try {
                    node = node.path(Integer.parseInt(index));
                } catch (NumberFormatException ex) {
                    return null;
                }
            } else {
                node = node.path(token);
            }
            if (node.isMissingNode()) {
                return null;
            }
        }
        return node;
    }

    public static String readAsText(JsonNode root, String expression) {
        JsonNode node = find(root, expression);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual() || node.isNumber() || node.isBoolean()) {
            return node.asText();
        }
        return node.toString();
    }
}
