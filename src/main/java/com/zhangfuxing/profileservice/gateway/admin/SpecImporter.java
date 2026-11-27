package com.zhangfuxing.profileservice.gateway.admin;

import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 把 OpenAPI / Postman Collection / HAR 转成 gateway endpoints YAML。
 * 只做结构与示例的转换，不执行任何外部请求；生成的 YAML 仍需走保存前的整体校验。
 */
@Component
public class SpecImporter {

    private static final Set<String> METHODS = Set.of(
            "get", "post", "put", "patch", "delete", "head", "options");

    private final ObjectMapper jsonMapper = JsonMapper.builder().build();

    public ImportResult preview(String content, String format, String baseUrl) {
        if (content == null || content.isBlank()) {
            throw new GatewayException(400, "IMPORT_CONTENT_EMPTY", "导入内容为空");
        }
        JsonNode root;
        try {
            root = jsonMapper.readTree(content);
        } catch (Exception ex) {
            throw new GatewayException(400, "IMPORT_PARSE_FAILED",
                    "JSON 解析失败：" + ex.getMessage());
        }
        String actual = resolveFormat(root, format);
        return switch (actual) {
            case "openapi" -> importOpenApi(root, actual);
            case "postman" -> importPostman(root, actual);
            case "har" -> importHar(root, actual);
            default -> throw new GatewayException(400, "IMPORT_FORMAT_UNSUPPORTED",
                    "不支持的导入格式：" + format + "，可选 auto/openapi/postman/har");
        };
    }

    private ImportResult importOpenApi(JsonNode root, String format) {
        List<Map<String, Object>> endpoints = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        List<String> warnings = new ArrayList<>();
        JsonNode paths = root.path("paths");
        if (!paths.isObject()) {
            throw new GatewayException(400, "IMPORT_NO_PATHS", "OpenAPI 文档缺少 paths");
        }
        for (Map.Entry<String, JsonNode> pathEntry : paths.properties()) {
            String path = pathEntry.getKey();
            JsonNode pathItem = pathEntry.getValue();
            for (String method : METHODS) {
                JsonNode operation = pathItem.path(method);
                if (!operation.isObject()) {
                    continue;
                }
                String id = uniqueId(operation.path("operationId").asText(""), method, path, ids);
                Map<String, Object> endpoint = baseEndpoint(id, path, method, operation, warnings);
                List<Map<String, Object>> params = new ArrayList<>();
                collectOpenApiParams(params, pathItem.path("parameters"), warnings);
                collectOpenApiParams(params, operation.path("parameters"), warnings);
                addPathParams(params, path);
                if (!params.isEmpty()) {
                    endpoint.put("request", Map.of("params", params));
                }
                JsonNode responses = operation.path("responses");
                Map<String, Object> response = openApiResponse(responses, warnings);
                endpoint.put("response", response);
                endpoints.add(endpoint);
            }
        }
        return new ImportResult(format, endpoints.size(), dump(endpoints, format), warnings);
    }

    private void collectOpenApiParams(List<Map<String, Object>> params, JsonNode nodes,
                                      List<String> warnings) {
        if (!nodes.isArray()) {
            return;
        }
        for (JsonNode node : nodes) {
            String name = node.path("name").asText("");
            String in = node.path("in").asText("query").toUpperCase(Locale.ROOT);
            if (name.isBlank() || !Set.of("QUERY", "PATH", "HEADER", "COOKIE").contains(in)) {
                warnings.add("跳过不支持的 OpenAPI 参数: " + name + " in=" + in);
                continue;
            }
            Map<String, Object> param = new LinkedHashMap<>();
            param.put("name", name);
            param.put("in", in);
            param.put("required", node.path("required").asBoolean(false));
            String type = node.path("schema").path("type").asText("");
            if (!type.isBlank()) {
                param.put("type", mapType(type));
            }
            if (node.path("description").asText("").length() > 0) {
                param.put("description", node.path("description").asText());
            }
            params.add(param);
        }
    }

    private Map<String, Object> openApiResponse(JsonNode responses, List<String> warnings) {
        if (!responses.isObject()) {
            return Map.of("type", "empty");
        }
        String code = null;
        for (String candidate : List.of("200", "201", "202", "204", "default")) {
            if (responses.has(candidate)) {
                code = candidate;
                break;
            }
        }
        if (code == null) {
            Iterator<String> names = responses.propertyNames().iterator();
            code = names.hasNext() ? names.next() : "200";
        }
        JsonNode response = responses.path(code);
        int status = "default".equals(code) ? 200 : safeInt(code, 200);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        JsonNode content = response.path("content");
        if (status == 204 || !content.isObject() || content.isEmpty()) {
            result.put("type", "empty");
            return result;
        }
        String mediaType = content.has("application/json") ? "application/json"
                : content.properties().iterator().next().getKey();
        JsonNode media = content.path(mediaType);
        Object example = exampleOf(media);
        if (example == null) {
            example = Map.of("code", 0);
        }
        if (mediaType.contains("json")) {
            result.put("type", "json");
            result.put("json", example);
        } else if (mediaType.startsWith("text/") || mediaType.contains("xml")) {
            result.put("type", mediaType.contains("xml") ? "xml" : "text");
            if (mediaType.contains("xml")) {
                result.put("xml", example);
            } else {
                result.put("body", String.valueOf(example));
            }
        } else {
            result.put("type", "text");
            result.put("body", String.valueOf(example));
            warnings.add("非 JSON/文本响应已降级为 text: " + mediaType);
        }
        return result;
    }

    private ImportResult importPostman(JsonNode root, String format) {
        List<Map<String, Object>> endpoints = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        List<String> warnings = new ArrayList<>();
        collectPostmanItems(root.path("item"), endpoints, ids, warnings);
        return new ImportResult(format, endpoints.size(), dump(endpoints, format), warnings);
    }

    private void collectPostmanItems(JsonNode items, List<Map<String, Object>> endpoints,
                                     Set<String> ids, List<String> warnings) {
        if (!items.isArray()) {
            return;
        }
        for (JsonNode item : items) {
            if (item.has("item")) {
                collectPostmanItems(item.path("item"), endpoints, ids, warnings);
                continue;
            }
            JsonNode request = item.path("request");
            if (!request.isObject()) {
                continue;
            }
            String method = request.path("method").asText("GET").toLowerCase(Locale.ROOT);
            String url = request.path("url").isObject()
                    ? request.path("url").path("raw").asText("")
                    : request.path("url").asText("");
            String path = pathOf(url);
            String id = uniqueId(item.path("name").asText(""), method, path, ids);
            Map<String, Object> endpoint = baseEndpoint(id, path, method, item, warnings);
            List<Map<String, Object>> params = new ArrayList<>();
            addUrlParams(params, url);
            addPathParams(params, path);
            for (JsonNode header : request.path("header")) {
                String name = header.path("key").asText("");
                if (!name.isBlank() && !Set.of("host", "content-length").contains(name.toLowerCase(Locale.ROOT))) {
                    params.add(Map.of("name", name, "in", "HEADER", "required", false));
                }
            }
            if (!params.isEmpty()) {
                endpoint.put("request", Map.of("params", params));
            }
            endpoint.put("response", postmanResponse(item.path("response"), warnings));
            endpoints.add(endpoint);
        }
    }

    private Map<String, Object> postmanResponse(JsonNode responses, List<String> warnings) {
        if (!responses.isArray() || responses.isEmpty()) {
            return Map.of("type", "json", "json", Map.of("code", 0));
        }
        JsonNode response = responses.get(0);
        int status = safeInt(response.path("code").asText("200"), 200);
        String body = response.path("body").asText("");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        if (status == 204 || body.isBlank()) {
            result.put("type", "empty");
            return result;
        }
        Object parsed = parseJson(body);
        if (parsed != null) {
            result.put("type", "json");
            result.put("json", parsed);
        } else {
            result.put("type", "text");
            result.put("body", body);
            warnings.add("Postman 响应体不是 JSON，已按 text 导入: " + response.path("name").asText(""));
        }
        return result;
    }

    private ImportResult importHar(JsonNode root, String format) {
        List<Map<String, Object>> endpoints = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        List<String> warnings = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JsonNode entries = root.path("log").path("entries");
        if (!entries.isArray()) {
            throw new GatewayException(400, "IMPORT_NO_HAR_ENTRIES", "HAR 缺少 log.entries");
        }
        for (JsonNode entry : entries) {
            JsonNode request = entry.path("request");
            String method = request.path("method").asText("GET").toLowerCase(Locale.ROOT);
            String url = request.path("url").asText("");
            String path = pathOf(url);
            if (!seen.add(method + " " + path)) {
                continue;
            }
            String id = uniqueId("", method, path, ids);
            Map<String, Object> endpoint = baseEndpoint(id, path, method, entry, warnings);
            List<Map<String, Object>> params = new ArrayList<>();
            addUrlParams(params, url);
            addPathParams(params, path);
            if (!params.isEmpty()) {
                endpoint.put("request", Map.of("params", params));
            }
            endpoint.put("response", harResponse(entry.path("response"), warnings));
            endpoints.add(endpoint);
        }
        return new ImportResult(format, endpoints.size(), dump(endpoints, format), warnings);
    }

    private Map<String, Object> harResponse(JsonNode response, List<String> warnings) {
        int status = response.path("status").asInt(200);
        JsonNode content = response.path("content");
        String text = content.path("text").asText("");
        String mimeType = content.path("mimeType").asText("");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        if (status == 204 || text.isBlank()) {
            result.put("type", "empty");
            return result;
        }
        Object parsed = parseJson(text);
        if (parsed != null && mimeType.contains("json")) {
            result.put("type", "json");
            result.put("json", parsed);
        } else if (mimeType.contains("xml")) {
            result.put("type", "xml");
            result.put("xml", text);
        } else {
            result.put("type", "text");
            result.put("body", text);
            if (!mimeType.startsWith("text/")) {
                warnings.add("HAR 非文本响应已降级为 text: " + mimeType);
            }
        }
        return result;
    }

    private Map<String, Object> baseEndpoint(String id, String path, String method,
                                             JsonNode source, List<String> warnings) {
        Map<String, Object> endpoint = new LinkedHashMap<>();
        endpoint.put("id", id);
        endpoint.put("path", path);
        endpoint.put("methods", List.of(method.toUpperCase(Locale.ROOT)));
        String description = source.path("description").asText("");
        if (description.isBlank()) {
            description = source.path("name").asText("");
        }
        if (!description.isBlank()) {
            endpoint.put("description", description);
        }
        JsonNode tags = source.path("tags");
        if (tags.isArray() && !tags.isEmpty()) {
            List<String> values = new ArrayList<>();
            for (JsonNode tag : tags) {
                values.add(tag.isTextual() ? tag.asText() : tag.path("name").asText(""));
            }
            values.removeIf(String::isBlank);
            if (!values.isEmpty()) {
                endpoint.put("tags", values);
            }
        }
        if (!path.startsWith("/") || path.contains(" ")) {
            warnings.add("路径已跳过（不是合法绝对路径）: " + path);
        }
        return endpoint;
    }

    private String resolveFormat(JsonNode root, String format) {
        if (format != null && !format.isBlank() && !"auto".equalsIgnoreCase(format)) {
            return format.toLowerCase(Locale.ROOT);
        }
        if (root.has("openapi") || root.has("swagger")) {
            return "openapi";
        }
        if (root.has("log") && root.path("log").has("entries")) {
            return "har";
        }
        if (root.has("info") && root.has("item")) {
            return "postman";
        }
        throw new GatewayException(400, "IMPORT_FORMAT_UNKNOWN",
                "无法自动识别导入格式，请显式指定 openapi/postman/har");
    }

    private String uniqueId(String raw, String method, String path, Set<String> used) {
        String base = slug(raw);
        if (base.isBlank()) {
            base = slug(method + "-" + path);
        }
        String id = base.isBlank() ? "imported-endpoint" : base;
        int index = 2;
        while (!used.add(id)) {
            id = base + "-" + index++;
        }
        return id;
    }

    private String slug(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
    }

    private String pathOf(String url) {
        if (url == null || url.isBlank()) {
            return "/";
        }
        String value = url.trim();
        if (value.contains("://")) {
            try {
                URI uri = URI.create(value);
                String path = uri.getPath();
                return path == null || path.isBlank() ? "/" : path;
            } catch (Exception ignored) {
                // 含 {{变量}} 的 URL 不是合法 URI，走下面的手工截取。
            }
        }
        int start = value.indexOf("}}");
        if (value.startsWith("{{") && start > 0) {
            value = value.substring(start + 2);
        } else if (value.contains("://")) {
            int scheme = value.indexOf("://");
            int slash = value.indexOf('/', scheme + 3);
            value = slash < 0 ? "/" : value.substring(slash);
        }
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        if (!value.startsWith("/")) {
            value = "/" + value;
        }
        return value.replaceAll(":([A-Za-z0-9_]+)", "{$1}");
    }

    private void addUrlParams(List<Map<String, Object>> params, String url) {
        if (url == null) {
            return;
        }
        int query = url.indexOf('?');
        if (query < 0) {
            return;
        }
        String queryString = url.substring(query + 1);
        int fragment = queryString.indexOf('#');
        if (fragment >= 0) {
            queryString = queryString.substring(0, fragment);
        }
        Set<String> seen = new HashSet<>();
        for (String pair : queryString.split("&")) {
            String name = pair.split("=", 2)[0];
            if (!name.isBlank() && seen.add(name)) {
                params.add(Map.of("name", name, "in", "QUERY", "required", false));
            }
        }
    }

    private void addPathParams(List<Map<String, Object>> params, String path) {
        Set<String> existing = new HashSet<>();
        for (Map<String, Object> param : params) {
            if ("PATH".equals(param.get("in"))) {
                existing.add(String.valueOf(param.get("name")));
            }
        }
        for (String part : path.split("/")) {
            if (part.startsWith("{") && part.endsWith("}") && part.length() > 2) {
                String name = part.substring(1, part.length() - 1);
                if (existing.add(name)) {
                    params.add(Map.of("name", name, "in", "PATH", "required", true));
                }
            }
        }
    }

    private Object exampleOf(JsonNode media) {
        if (media.has("example")) {
            return toJava(media.path("example"));
        }
        JsonNode schema = media.path("schema");
        if (schema.has("example")) {
            return toJava(schema.path("example"));
        }
        if (schema.isObject()) {
            return sample(schema);
        }
        return null;
    }

    private Object sample(JsonNode schema) {
        String type = schema.path("type").asText("");
        if ("object".equals(type) || schema.has("properties")) {
            Map<String, Object> value = new LinkedHashMap<>();
            JsonNode properties = schema.path("properties");
            for (Map.Entry<String, JsonNode> entry : properties.properties()) {
                value.put(entry.getKey(), sample(entry.getValue()));
            }
            return value;
        }
        if ("array".equals(type)) {
            return List.of(sample(schema.path("items")));
        }
        if ("integer".equals(type)) {
            return 0;
        }
        if ("number".equals(type)) {
            return 0.0;
        }
        if ("boolean".equals(type)) {
            return true;
        }
        String format = schema.path("format").asText("");
        if ("date".equals(format)) {
            return "2026-01-01";
        }
        if ("date-time".equals(format)) {
            return "2026-01-01T00:00:00";
        }
        return "string";
    }

    private Object parseJson(String value) {
        try {
            return toJava(jsonMapper.readTree(value));
        } catch (Exception ex) {
            return null;
        }
    }

    private Object toJava(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                map.put(entry.getKey(), toJava(entry.getValue()));
            }
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonNode item : node) {
                list.add(toJava(item));
            }
            return list;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        return node.asText();
    }

    private String dump(List<Map<String, Object>> endpoints, String format) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setPrettyFlow(true);
        Yaml yaml = new Yaml(options);
        String body = yaml.dump(Map.of("endpoints", endpoints));
        return "# 由 profile-service 从 " + format + " 导入，保存前请校验\n" + body;
    }

    private String mapType(String type) {
        return switch (type) {
            case "integer" -> "INT";
            case "number" -> "DOUBLE";
            case "boolean" -> "BOOLEAN";
            default -> "STRING";
        };
    }

    private int safeInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public record ImportResult(String format,
                               int endpointCount,
                               String yaml,
                               List<String> warnings) {
    }
}
