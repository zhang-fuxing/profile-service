package com.example.profileservice.gateway.request;

import com.example.profileservice.gateway.config.GatewayProperties;
import com.example.profileservice.gateway.model.ParamLocation;
import com.example.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.NullNode;

import java.time.LocalDate;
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
        // fake:date:-7 里的 :- 是负号，不是默认值分隔符
        if (defaultIndex > 0 && !expr.startsWith("fake:date:")) {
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
            return queryValue(expr.substring("query.".length()), context);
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
        if (expr.startsWith("file.")) {
            return uploadValue(expr.substring("file.".length()), context);
        }
        if (expr.startsWith("fake:")) {
            return fakeValue(expr.substring("fake:".length()));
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

    private static final String[] SURNAMES = {
            "赵", "钱", "孙", "李", "周", "吴", "郑", "王", "冯", "陈",
            "褚", "卫", "蒋", "沈", "韩", "杨", "朱", "秦", "尤", "许"};

    private static final String[] GIVEN_NAMES = {
            "子涵", "雨桐", "浩然", "思远", "欣怡", "梓萱", "宇航", "嘉怡",
            "明轩", "若曦", "俊杰", "诗涵", "天佑", "梦琪", "志强", "佳琪",
            "文博", "静怡", "晨曦", "雅婷"};

    private static final String[] PHONE_PREFIXES = {
            "130", "131", "132", "133", "135", "136", "137", "138", "139",
            "150", "151", "152", "155", "156", "157", "158", "159",
            "176", "177", "178", "180", "181", "182", "183", "185", "186", "187", "188", "189"};

    private static final String[] ID_AREAS = {
            "110101", "110105", "310101", "310104", "440106", "440305",
            "330106", "320102", "420106", "510107", "610113", "370102"};

    private static final int[] ID_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};

    private static final char[] ID_CHECKSUM = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};

    private Object fakeValue(String kind) {
        if (kind == null || kind.isBlank()) {
            return null;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        if (kind.equals("name")) {
            return SURNAMES[random.nextInt(SURNAMES.length)]
                    + GIVEN_NAMES[random.nextInt(GIVEN_NAMES.length)];
        }
        if (kind.equals("phone")) {
            return PHONE_PREFIXES[random.nextInt(PHONE_PREFIXES.length)]
                    + String.format("%08d", random.nextInt(100_000_000));
        }
        if (kind.equals("id-card")) {
            return idCard(random);
        }
        if (kind.startsWith("date:")) {
            return fakeDate(kind.substring("date:".length()));
        }
        throw new GatewayException(500, "INVALID_PLACEHOLDER",
                "fake 用法: ${fake:name} / ${fake:phone} / ${fake:id-card} / ${fake:date:±n}");
    }

    private String idCard(ThreadLocalRandom random) {
        String area = ID_AREAS[random.nextInt(ID_AREAS.length)];
        LocalDate birthday = LocalDate.now()
                .minusYears(18 + random.nextInt(43))
                .minusDays(random.nextInt(365));
        String serial = String.format("%03d", random.nextInt(1000));
        String first17 = area + birthday.format(DateTimeFormatter.BASIC_ISO_DATE) + serial;
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += Character.digit(first17.charAt(i), 10) * ID_WEIGHTS[i];
        }
        return first17 + ID_CHECKSUM[sum % 11];
    }

    private String fakeDate(String spec) {
        String value = spec == null ? "" : spec.trim();
        int colon = value.indexOf(':');
        String offsetPart = colon > 0 ? value.substring(0, colon) : value;
        String pattern = colon > 0 ? value.substring(colon + 1) : "yyyy-MM-dd";
        try {
            long offset = offsetPart.isEmpty() ? 0 : Long.parseLong(offsetPart.replace("+", ""));
            return LocalDate.now().plusDays(offset).format(DateTimeFormatter.ofPattern(pattern));
        } catch (Exception ex) {
            throw new GatewayException(500, "INVALID_PLACEHOLDER",
                    "fake:date 用法: ${fake:date:-7} 或 ${fake:date:+3:yyyyMMdd}");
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
            Map<String, Object> summary = new java.util.LinkedHashMap<>();
            summary.put("filename", file.filename());
            summary.put("contentType", file.contentType());
            summary.put("size", file.size());
            return summary;
        }
        return switch (spec.substring(dot + 1)) {
            case "filename" -> file.filename();
            case "content-type" -> file.contentType();
            case "size" -> file.size();
            case "base64" -> java.util.Base64.getEncoder().encodeToString(file.content());
            case "text" -> new String(file.content(), java.nio.charset.StandardCharsets.UTF_8);
            default -> null;
        };
    }

    private Object storeValue(String path, GatewayRequestContext context) {        Map<String, Object> values = context.storeValues();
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
