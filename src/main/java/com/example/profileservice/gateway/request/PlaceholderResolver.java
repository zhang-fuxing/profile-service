package com.example.profileservice.gateway.request;

import com.example.profileservice.gateway.config.GatewayProperties;
import com.example.profileservice.gateway.model.ParamLocation;
import com.example.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.NullNode;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 响应模板占位符引擎。语法 {@code ${表达式}}，支持 {@code ${表达式:-默认值}}。
 *
 * <p>表达式分类：</p>
 * <ul>
 *     <li>命名空间：params / query / path / header / cookie / form / json / endpoint</li>
 *     <li>内置：uuid、seq、now、now:格式、timestamp、traceId、body、method、path、queryString、random:位数、random-int:min,max</li>
 *     <li>未声明参数名直写：{@code ${profileId}} 等价于 {@code ${params.profileId}}</li>
 * </ul>
 */
@Component
public class PlaceholderResolver {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]*)}");

    private static final Pattern WHOLE = Pattern.compile("^\\s*\\$\\{([^}]+)}\\s*$");

    private static final DateTimeFormatter DEFAULT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /**
     * 请求头缺失时返回 JSON null。请求头属于可选元数据，缺失是常态，
     * 因此不参与 strict-placeholders 报错，也不返回空串（空串在 JSON 里会变成 ""，容易被误读）。
     * 结构化 json 里渲染为 null；文本/响应头/文件模板里经 {@link NullNode#asText()} 输出 "null"。
     */
    private static final JsonNode MISSING_HEADER_VALUE = NullNode.getInstance();

    private final GatewayProperties properties;

    private final ObjectMapper objectMapper;

    private final AtomicLong sequence = new AtomicLong();

    public PlaceholderResolver(GatewayProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /**
     * 渲染模板中的全部占位符。
     */
    public String render(String template, GatewayRequestContext context) {
        if (template == null || template.isEmpty() || template.indexOf("${") < 0) {
            return template;
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            Object value = resolveExpression(matcher.group(1), context);
            matcher.appendReplacement(result, Matcher.quoteReplacement(toText(value)));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    /**
     * 解析单个表达式。结构化 JSON/XML 响应里若某个字符串整体就是一个占位符，
     * 会保留其原始类型（数字/布尔/数组/对象）。
     */
    public Object resolveExpression(String expression, GatewayRequestContext context) {
        String expr = expression == null ? "" : expression.trim();
        int defaultIndex = expr.indexOf(":-");
        String fallback = null;
        if (defaultIndex > 0) {
            fallback = expr.substring(defaultIndex + 2);
            expr = expr.substring(0, defaultIndex).trim();
        }
        Object value = lookup(expr, context);
        boolean empty = value == null || (value instanceof String text && text.isEmpty());
        if (empty && fallback != null) {
            return fallback;
        }
        if (empty) {
            if (isHeaderReference(expr, context)) {
                return MISSING_HEADER_VALUE;
            }
            if (properties.isStrictPlaceholders()) {
                throw new GatewayException(500, "PLACEHOLDER_NOT_FOUND",
                        "占位符 ${" + expression.trim() + "} 无法解析，接口 " + context.endpoint().getId());
            }
            return null;
        }
        return value;
    }

    /**
     * 判断表达式是否指向请求头：显式 {@code header.<name>}，或声明为 HEADER 的入参（含裸名写法）。
     * 这类缺失按「null」处理，而不是报占位符错误。
     */
    private boolean isHeaderReference(String expr, GatewayRequestContext context) {
        if (expr.startsWith("header.")) {
            return true;
        }
        String name = expr.startsWith("params.") ? expr.substring("params.".length()) : expr;
        return context.isDeclaredHeader(name);
    }

    /**
     * 判断字符串是否「整体就是一个占位符」，返回其中表达式。
     */
    public static Optional<String> wholeExpression(String text) {
        if (text == null) {
            return Optional.empty();
        }
        Matcher matcher = WHOLE.matcher(text);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    private Object lookup(String expr, GatewayRequestContext context) {
        if (expr.isEmpty()) {
            return null;
        }
        if (expr.startsWith("params.")) {
            return context.declaredValue(expr.substring("params.".length()));
        }
        if (expr.startsWith("query.")) {
            return context.effectiveValue(ParamLocation.QUERY, expr.substring("query.".length()));
        }
        if (expr.startsWith("path.")) {
            return context.effectiveValue(ParamLocation.PATH, expr.substring("path.".length()));
        }
        if (expr.startsWith("store.")) {
            return storeValue(expr.substring("store.".length()), context);
        }
        if (expr.startsWith("header.")) {
            return context.effectiveValue(ParamLocation.HEADER, expr.substring("header.".length()));
        }
        if (expr.startsWith("cookie.")) {
            return context.effectiveValue(ParamLocation.COOKIE, expr.substring("cookie.".length()));
        }
        if (expr.startsWith("form.")) {
            return context.effectiveValue(ParamLocation.FORM, expr.substring("form.".length()));
        }
        if (expr.startsWith("json.")) {
            return toJavaValue(JsonPathLite.find(context.json(), expr.substring("json.".length())));
        }
        if (expr.startsWith("endpoint.")) {
            String field = expr.substring("endpoint.".length());
            return switch (field) {
                case "id" -> context.endpoint().getId();
                case "path" -> context.endpoint().getPath();
                default -> null;
            };
        }

        switch (expr) {
            case "uuid":
                return UUID.randomUUID().toString();
            case "seq":
                return sequence.incrementAndGet();
            case "timestamp":
                return System.currentTimeMillis();
            case "traceId", "trace-id", "requestId":
                return context.traceId();
            case "body":
                return context.rawBodyText();
            case "method":
                return context.request().getMethod();
            case "path":
                return context.request().getRequestURI();
            case "queryString":
                return context.request().getQueryString();
            case "now":
                return LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).format(DEFAULT_TIME);
            default:
                break;
        }

        if (expr.startsWith("now:")) {
            try {
                return LocalDateTime.now().format(DateTimeFormatter.ofPattern(expr.substring("now:".length())));
            } catch (Exception ex) {
                throw new GatewayException(500, "INVALID_TIME_PATTERN",
                        "占位符时间格式非法: " + expr);
            }
        }
        if (expr.startsWith("random-int:")) {
            String[] parts = expr.substring("random-int:".length()).split(",");
            try {
                int min = Integer.parseInt(parts[0].trim());
                int max = Integer.parseInt(parts[1].trim());
                return ThreadLocalRandom.current().nextInt(min, max + 1);
            } catch (Exception ex) {
                throw new GatewayException(500, "INVALID_PLACEHOLDER", "random-int 用法: ${random-int:100,999}");
            }
        }
        if (expr.startsWith("random:")) {
            try {
                int digits = Integer.parseInt(expr.substring("random:".length()));
                if (digits < 1 || digits > 18) {
                    throw new NumberFormatException("digits out of range");
                }
                long base = (long) Math.pow(10, digits - 1);
                long bound = (long) Math.pow(10, digits) - base;
                return base + ThreadLocalRandom.current().nextLong(bound);
            } catch (Exception ex) {
                throw new GatewayException(500, "INVALID_PLACEHOLDER", "random 用法: ${random:6}，位数 1-18");
            }
        }

        Object declared = context.declaredValue(expr);
        return declared;
    }

    private Object storeValue(String path, GatewayRequestContext context) {
        Map<String, Object> values = context.storeValues();
        if (values.containsKey(path)) {
            return values.get(path);
        }
        if (path.startsWith("item.")) {
            Object item = values.get("item");
            if (item instanceof Map<?, ?> map) {
                return map.get(path.substring("item.".length()));
            }
        }
        return null;
    }

    private Object toJavaValue(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return objectMapper.convertValue(node, Object.class);
    }

    private String toText(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof JsonNode node) {
            if (node.isNull() || node.isMissingNode()) {
                return "null";
            }
            return node.isValueNode() ? node.asText() : node.toString();
        }
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception ex) {
                return String.valueOf(value);
            }
        }
        return String.valueOf(value);
    }
}
