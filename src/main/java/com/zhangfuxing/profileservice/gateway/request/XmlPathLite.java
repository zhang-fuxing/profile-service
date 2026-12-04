package com.zhangfuxing.profileservice.gateway.request;

import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

/**
 * 轻量 XML 路径读取，语义与 {@link JsonPathLite} 对齐：
 * 支持 {@code user.name}、{@code items[0].sku}、{@code /user/name} 三种写法。
 *
 * <p>树由 {@link XmlBodyParser} 生成：元素是键、同名兄弟元素是列表、属性键带 {@code @} 前缀。
 * 不引入表达式引擎，避免配置面过宽。</p>
 */
public final class XmlPathLite {

    /** 只用于把 Map/List 子树序列化成 JSON 文本，供 {@code type: JSON} 的参数复用。 */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private XmlPathLite() {
    }

    /**
     * 按路径读取节点。不存在返回 {@code null}；叶子返回字符串，子树返回 Map/List。
     */
    public static Object find(Object root, String expression) {
        if (root == null || expression == null || expression.isBlank()) {
            return null;
        }
        String normalized = expression.trim();
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        normalized = normalized.replace("[", ".[");
        Object node = root;
        for (String token : normalized.split("\\.")) {
            if (token.isEmpty()) {
                continue;
            }
            if (node == null) {
                return null;
            }
            if (token.startsWith("[") && token.endsWith("]")) {
                if (!(node instanceof List<?> list)) {
                    return null;
                }
                try {
                    int index = Integer.parseInt(token.substring(1, token.length() - 1).trim());
                    node = index >= 0 && index < list.size() ? list.get(index) : null;
                } catch (NumberFormatException ex) {
                    return null;
                }
            } else {
                if (!(node instanceof Map<?, ?> map)) {
                    return null;
                }
                node = map.get(token);
            }
        }
        return node;
    }

    /**
     * 读取为字符串：叶子原样返回，子树序列化成 JSON，便于统一交给参数类型转换。
     */
    public static String readAsText(Object root, String expression) {
        Object value = find(root, expression);
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            try {
                return JSON.writeValueAsString(value);
            } catch (Exception ex) {
                return String.valueOf(value);
            }
        }
        return String.valueOf(value);
    }
}
