package com.zhangfuxing.profileservice.gateway.request;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.model.ParamLocation;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import com.zhangfuxing.profileservice.gateway.support.PlaceholderSyntax;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.NullNode;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 响应模板占位符引擎。语法 {@code ${表达式}}，支持 {@code ${表达式:-默认值}}。
 *
 * <p>解析顺序由注册表固定为：</p>
 * <ol>
 *     <li>无参内置函数（精确匹配，如 {@code uuid}、{@code now}）</li>
 *     <li>带前缀的命名空间/函数（最长前缀优先，如 {@code params.}、{@code fake:}、{@code now:格式}）</li>
 *     <li>未声明参数名直写兜底：{@code ${profileId}} 等价于 {@code ${params.profileId}}</li>
 * </ol>
 *
 * <p>新增占位符只需在 {@code registerResolvers()} 中注册一个精确函数或前缀函数，
 * 并把名称登记到 {@link PlaceholderSyntax}；{@code lookup} 本身不需要改动。</p>
 */
@Component
public class PlaceholderResolver {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]*)}");

    private static final Pattern WHOLE = Pattern.compile("^\\s*\\$\\{([^}]+)}\\s*$");

    private static final DateTimeFormatter DEFAULT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private static final String ENDPOINT_FIELD_ID = "id";
    private static final String ENDPOINT_FIELD_PATH = "path";

    /**
     * 请求头缺失时返回 JSON null。请求头属于可选元数据，缺失是常态，
     * 因此不参与 strict-placeholders 报错，也不返回空串（空串在 JSON 里会变成 ""，容易被误读）。
     * 结构化 json 里渲染为 null；文本/响应头/文件模板里经 {@link NullNode#asString()} 输出 "null"。
     */
    private static final JsonNode MISSING_HEADER_VALUE = NullNode.getInstance();

    private record PrefixResolver(String prefix,
                                  BiFunction<String, GatewayRequestContext, Object> handler) {
    }

    private final GatewayProperties properties;

    private final ObjectMapper objectMapper;

    private final SpelEvaluator spelEvaluator;

    private final AtomicLong sequence = new AtomicLong();

    private final Map<String, Function<GatewayRequestContext, Object>> exactResolvers = new LinkedHashMap<>();

    private final List<PrefixResolver> prefixResolvers = new ArrayList<>();

    public PlaceholderResolver(GatewayProperties properties,
                               ObjectMapper objectMapper,
                               SpelEvaluator spelEvaluator) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.spelEvaluator = spelEvaluator;
        registerResolvers();
    }

    /**
     * 渲染模板中的全部占位符。
     */
    public String render(String template, GatewayRequestContext context) {
        if (template == null || !template.contains("${")) {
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
        // fake:date:-7 里的 :- 是负号，不是默认值分隔符
        if (defaultIndex > 0 && !expr.startsWith(PlaceholderSyntax.FAKE_DATE)) {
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
                        "占位符 ${" + expr + "} 无法解析，接口 " + context.endpoint().getId());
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
        if (expr.startsWith(PlaceholderSyntax.HEADER)) {
            return true;
        }
        String name = expr.startsWith(PlaceholderSyntax.PARAMS)
                ? expr.substring(PlaceholderSyntax.PARAMS.length()) : expr;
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

    /**
     * 注册内置函数。函数名与前缀常量统一放在 {@link PlaceholderSyntax}，
     * 这里只做「名字 → 实现」的绑定，不再散落 if 判断。
     */
    private void registerResolvers() {
        exact(PlaceholderSyntax.UUID, context -> UUID.randomUUID().toString());
        exact(PlaceholderSyntax.SEQ, context -> sequence.incrementAndGet());
        exact(PlaceholderSyntax.TIMESTAMP, context -> System.currentTimeMillis());
        exact(PlaceholderSyntax.TRACE_ID, GatewayRequestContext::traceId);
        exact(PlaceholderSyntax.TRACE_ID_ALIAS, GatewayRequestContext::traceId);
        exact(PlaceholderSyntax.REQUEST_ID, GatewayRequestContext::traceId);
        exact(PlaceholderSyntax.BODY, GatewayRequestContext::rawBodyText);
        exact(PlaceholderSyntax.METHOD, context -> context.request().getMethod());
        exact(PlaceholderSyntax.PATH_URI, context -> context.request().getRequestURI());
        exact(PlaceholderSyntax.QUERY_STRING, context -> context.request().getQueryString());
        exact(PlaceholderSyntax.NOW, context ->
                LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).format(DEFAULT_TIME));

        prefix(PlaceholderSyntax.PARAMS, (name, context) -> context.declaredValue(name));
        prefix(PlaceholderSyntax.QUERY, this::queryValue);
        prefix(PlaceholderSyntax.PATH,
                (name, context) -> context.effectiveValue(ParamLocation.PATH, name));
        prefix(PlaceholderSyntax.STORE, this::storeValue);
        prefix(PlaceholderSyntax.ROW, (path, context) -> queryRowValue(path, context));
        prefix(PlaceholderSyntax.HEADER,
                (name, context) -> context.effectiveValue(ParamLocation.HEADER, name));
        prefix(PlaceholderSyntax.COOKIE,
                (name, context) -> context.effectiveValue(ParamLocation.COOKIE, name));
        prefix(PlaceholderSyntax.FORM,
                (name, context) -> context.effectiveValue(ParamLocation.FORM, name));
        prefix(PlaceholderSyntax.JSON, (jsonPath, context) ->
                toJavaValue(JsonPathLite.find(context.json(), jsonPath)));
        prefix(PlaceholderSyntax.XML, (xmlPath, context) ->
                XmlPathLite.readAsText(context.xmlRoot(), xmlPath));
        prefix(PlaceholderSyntax.FILE, this::uploadValue);
        prefix(PlaceholderSyntax.FAKE, (kind, context) -> FakeDataGenerator.generate(kind));
        prefix(PlaceholderSyntax.ENDPOINT, this::endpointValue);
        prefix(PlaceholderSyntax.NOW_PATTERN, this::nowFormatted);
        prefix(PlaceholderSyntax.RANDOM_INT, this::randomInt);
        prefix(PlaceholderSyntax.RANDOM, this::randomDigits);
        prefix(PlaceholderSyntax.SPEL, spelEvaluator::evaluate);

        // 最长前缀优先：random-int: 必须先于 random: 命中，未来新增包含关系的前缀也不会互相遮挡。
        prefixResolvers.sort(Comparator.comparingInt((PrefixResolver resolver) ->
                resolver.prefix().length()).reversed());
    }

    private void exact(String name, Function<GatewayRequestContext, Object> resolver) {
        exactResolvers.put(name, resolver);
    }

    private void prefix(String prefix,
                        BiFunction<String, GatewayRequestContext, Object> resolver) {
        prefixResolvers.add(new PrefixResolver(prefix, resolver));
    }

    private Object lookup(String expr, GatewayRequestContext context) {
        if (expr.isEmpty()) {
            return null;
        }
        Function<GatewayRequestContext, Object> exactResolver = exactResolvers.get(expr);
        if (exactResolver != null) {
            return exactResolver.apply(context);
        }
        for (PrefixResolver resolver : prefixResolvers) {
            if (expr.startsWith(resolver.prefix())) {
                return resolver.handler().apply(
                        expr.substring(resolver.prefix().length()), context);
            }
        }
        // 数据源查询结果：rows / row / count / truncated 作为裸变量名直接可引用。
        Map<String, Object> resultSet = context.resultSetValues();
        if (resultSet.containsKey(expr)) {
            return resultSet.get(expr);
        }
        return context.declaredValue(expr);
    }

    /** {@code ${row.字段}}：取首行的列值，列名大小写不敏感。 */
    private Object queryRowValue(String column, GatewayRequestContext context) {
        Object row = context.resultSetValues().get("row");
        if (row instanceof Map<?, ?> map) {
            return map.get(column);
        }
        return null;
    }

    private Object endpointValue(String field, GatewayRequestContext context) {
        return switch (field) {
            case ENDPOINT_FIELD_ID -> context.endpoint().getId();
            case ENDPOINT_FIELD_PATH -> context.endpoint().getPath();
            default -> null;
        };
    }

    private Object nowFormatted(String pattern, GatewayRequestContext context) {
        try {
            return LocalDateTime.now().format(DateTimeFormatter.ofPattern(pattern));
        } catch (Exception ex) {
            throw new GatewayException(500, "INVALID_TIME_PATTERN",
                    "占位符时间格式非法: " + PlaceholderSyntax.NOW_PATTERN + pattern);
        }
    }

    private Object randomInt(String range, GatewayRequestContext context) {
        String[] parts = range.split(",");
        try {
            int min = Integer.parseInt(parts[0].trim());
            int max = Integer.parseInt(parts[1].trim());
            return ThreadLocalRandom.current().nextInt(min, max + 1);
        } catch (Exception ex) {
            throw new GatewayException(500, "INVALID_PLACEHOLDER",
                    "random-int 用法: ${random-int:100,999}");
        }
    }

    private Object randomDigits(String value, GatewayRequestContext context) {
        try {
            int digits = Integer.parseInt(value);
            if (digits < 1 || digits > 18) {
                throw new NumberFormatException("digits out of range");
            }
            long base = (long) Math.pow(10, digits - 1);
            long bound = (long) Math.pow(10, digits) - base;
            return base + ThreadLocalRandom.current().nextLong(bound);
        } catch (Exception ex) {
            throw new GatewayException(500, "INVALID_PLACEHOLDER",
                    "random 用法: ${random:6}，位数 1-18");
        }
    }

    private Object queryValue(String spec, GatewayRequestContext context) {
        int bracket = spec.lastIndexOf('[');
        if (bracket > 0 && spec.endsWith("]")) {
            String name = spec.substring(0, bracket);
            String index = spec.substring(bracket + 1, spec.length() - 1).trim();
            List<String> values = context.queryValues() == null ? null : context.queryValues().get(name);
            if (values == null || values.isEmpty()) {
                return null;
            }
            if ("*".equals(index)) {
                return values;
            }
            try {
                int position = Integer.parseInt(index);
                return position >= 0 && position < values.size() ? values.get(position) : null;
            } catch (NumberFormatException ex) {
                throw new GatewayException(500, "INVALID_PLACEHOLDER",
                        "query 多值用法: ${query.tag[0]} 或 ${query.tag[*]}");
            }
        }
        return context.effectiveValue(ParamLocation.QUERY, spec);
    }

    private Object uploadValue(String spec, GatewayRequestContext context) {
        if (context.files() == null || context.files().isEmpty() || spec.isEmpty()) {
            return null;
        }
        int dot = spec.indexOf('.');
        String name = dot > 0 ? spec.substring(0, dot) : spec;
        UploadedFile file = context.files().get(name);
        if (file == null) {
            return null;
        }
        if (dot <= 0) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("filename", file.filename());
            summary.put("contentType", file.contentType());
            summary.put("size", file.size());
            return summary;
        }
        return switch (spec.substring(dot + 1)) {
            case "filename" -> file.filename();
            case "content-type" -> file.contentType();
            case "size" -> file.size();
            case "base64" -> Base64.getEncoder().encodeToString(file.content());
            case "text" -> new String(file.content(), java.nio.charset.StandardCharsets.UTF_8);
            default -> null;
        };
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
        if (node.isString()) {
            return node.asString();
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
            return node.isValueNode() ? node.asString() : node.toString();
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
