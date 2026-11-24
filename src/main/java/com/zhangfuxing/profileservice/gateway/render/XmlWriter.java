package com.zhangfuxing.profileservice.gateway.render;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 结构化数据 → XML 字符串。约定：
 * <ul>
 *     <li>顶层必须是单键对象，作为根元素</li>
 *     <li>键以 {@code @} 开头表示属性，如 {@code @id: 1001}</li>
 *     <li>数组渲染为同名容器 + 重复的子元素，子元素名默认 {@code item}，可按响应配置覆盖</li>
 * </ul>
 */
public final class XmlWriter {

    private XmlWriter() {
    }

    public static String write(Object tree) {
        return write(tree, "item");
    }

    /**
     * @param itemName 数组中每个元素的节点名，默认 item，可通过 {@code response.xml-item-name} 覆盖
     */
    public static String write(Object tree, String itemName) {
        if (!(tree instanceof Map<?, ?> map) || map.size() != 1) {
            throw new IllegalArgumentException("xml 响应顶层必须是单键对象，作为根元素");
        }
        String element = itemName == null || itemName.isBlank() ? "item" : itemName.trim();
        validateName(element);
        Map.Entry<?, ?> root = map.entrySet().iterator().next();
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
        appendElement(xml, String.valueOf(root.getKey()), root.getValue(), 0, element);
        return xml.toString();
    }

    private static void appendElement(StringBuilder xml, String name, Object value, int depth, String itemName) {
        validateName(name);
        indent(xml, depth);

        if (value instanceof Map<?, ?> map) {
            Map<String, String> attributes = new LinkedHashMap<>();
            Map<String, Object> children = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (key.startsWith("@")) {
                    attributes.put(key.substring(1), entry.getValue() == null ? "" : String.valueOf(entry.getValue()));
                } else {
                    children.put(key, entry.getValue());
                }
            }
            xml.append('<').append(name);
            appendAttributes(xml, attributes);
            if (children.isEmpty()) {
                xml.append("/>");
                return;
            }
            xml.append('>');
            for (Map.Entry<String, Object> child : children.entrySet()) {
                xml.append('\n');
                appendElement(xml, child.getKey(), child.getValue(), depth + 1, itemName);
            }
            xml.append('\n');
            indent(xml, depth);
            xml.append("</").append(name).append('>');
            return;
        }

        if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                xml.append('<').append(name).append("/>");
                return;
            }
            xml.append('<').append(name).append('>');
            for (Object item : list) {
                xml.append('\n');
                appendElement(xml, itemName, item, depth + 1, itemName);
            }
            xml.append('\n');
            indent(xml, depth);
            xml.append("</").append(name).append('>');
            return;
        }

        xml.append('<').append(name).append('>');
        if (value != null) {
            xml.append(escape(String.valueOf(value)));
        }
        xml.append("</").append(name).append('>');
    }

    private static void appendAttributes(StringBuilder xml, Map<String, String> attributes) {
        for (Map.Entry<String, String> attribute : attributes.entrySet()) {
            validateName(attribute.getKey());
            xml.append(' ').append(attribute.getKey()).append("=\"")
                    .append(escape(attribute.getValue())).append('"');
        }
    }

    private static void indent(StringBuilder xml, int depth) {
        xml.append("  ".repeat(Math.max(0, depth)));
    }

    private static void validateName(String name) {
        if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9._-]*")) {
            throw new IllegalArgumentException("非法的 XML 元素/属性名: " + name);
        }
    }

    private static String escape(String value) {
        StringBuilder escaped = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&apos;");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
