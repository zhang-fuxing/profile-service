package com.zhangfuxing.profileservice.gateway.openapi;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.core.GatewayRegistry;
import com.zhangfuxing.profileservice.gateway.model.ConditionDefinition;
import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamLocation;
import com.zhangfuxing.profileservice.gateway.model.ParamType;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.model.ScenarioDefinition;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 根据接口配置生成 OpenAPI 3.0 文档，方便导入 Apifox / Postman / Swagger UI 作为契约基线。
 * 场景剧本以 {@code x-scenarios} 扩展字段输出。
 */
@Component
public class OpenApiBuilder {

    private final GatewayProperties properties;

    public OpenApiBuilder(GatewayProperties properties) {
        this.properties = properties;
    }

    public Map<String, Object> build(GatewayRegistry.Snapshot snapshot) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("openapi", "3.0.3");

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", properties.getApiInfo().getTitle());
        info.put("version", properties.getApiInfo().getVersion());
        info.put("description", properties.getApiInfo().getDescription());
        document.put("info", info);

        Map<String, Object> paths = new LinkedHashMap<>();

        for (EndpointDefinition endpoint : snapshot.endpoints()) {
            if (!endpoint.isEnabled()) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> pathItem = (Map<String, Object>) paths.computeIfAbsent(
                    endpoint.getPath(), key -> new LinkedHashMap<String, Object>());

            List<String> methods = new ArrayList<>();
            if (endpoint.getMethods().isEmpty()) {
                methods.add("GET");
                methods.add("POST");
            } else {
                endpoint.getMethods().forEach(method -> methods.add(method.toLowerCase(Locale.ROOT)));
            }
            for (String method : methods) {
                pathItem.put(method, operation(endpoint));
            }
        }

        document.put("paths", paths);
        document.put("x-gateway-loaded-at", snapshot.loadedAt() == null ? "" : snapshot.loadedAt().toString());
        return document;
    }

    private Map<String, Object> operation(EndpointDefinition endpoint) {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("operationId", endpoint.getId());
        operation.put("summary", endpoint.getDescription() == null ? endpoint.getId() : endpoint.getDescription());
        if (!endpoint.getTags().isEmpty()) {
            operation.put("tags", endpoint.getTags());
        }

        List<Map<String, Object>> parameters = new ArrayList<>();
        List<ParamDefinition> jsonParams = new ArrayList<>();
        List<ParamDefinition> formParams = new ArrayList<>();
        List<ParamDefinition> xmlParams = new ArrayList<>();
        for (ParamDefinition param : endpoint.getRequest().getParams()) {
            if (param.getIn() == ParamLocation.JSON) {
                jsonParams.add(param);
            } else if (param.getIn() == ParamLocation.FORM) {
                formParams.add(param);
            } else if (param.getIn() == ParamLocation.XML) {
                xmlParams.add(param);
            } else {
                parameters.add(parameter(param));
            }
        }
        if (!parameters.isEmpty()) {
            operation.put("parameters", parameters);
        }

        if (!jsonParams.isEmpty() || !formParams.isEmpty() || !xmlParams.isEmpty()) {
            operation.put("requestBody", requestBody(endpoint, jsonParams, formParams, xmlParams));
        }

        ResponseDefinition response = endpoint.getResponse();
        Map<String, Object> responses = new LinkedHashMap<>();
        responses.put(String.valueOf(response.effectiveStatus()), responseObject(response));
        if (response.getDirectory() != null) {
            directoryOperation(operation, responses, response.getDirectory());
        }
        operation.put("responses", responses);

        if (!endpoint.getScenarios().isEmpty()) {
            List<Map<String, Object>> scenarios = new ArrayList<>();
            for (ScenarioDefinition scenario : endpoint.getScenarios()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", scenario.getName());
                if (scenario.getDescription() != null) {
                    item.put("description", scenario.getDescription());
                }
                item.put("delayMs", scenario.getDelayMs() == null ? endpoint.getDelayMs() : scenario.getDelayMs());
                if (scenario.getResponse() != null) {
                    item.put("status", scenario.getResponse().effectiveStatus());
                }
                List<Map<String, Object>> conditions = new ArrayList<>();
                for (ConditionDefinition condition : scenario.getWhen()) {
                    Map<String, Object> conditionMap = new LinkedHashMap<>();
                    conditionMap.put("source", condition.getSource());
                    conditionMap.put("key", condition.getKey());
                    if (condition.getValue() != null) {
                        conditionMap.put("value", condition.getValue());
                    }
                    if (condition.getMatches() != null) {
                        conditionMap.put("matches", condition.getMatches());
                    }
                    if (condition.getExists() != null) {
                        conditionMap.put("exists", condition.getExists());
                    }
                    if (!condition.getIn().isEmpty()) {
                        conditionMap.put("in", condition.getIn());
                    }
                    conditions.add(conditionMap);
                }
                item.put("when", conditions);
                scenarios.add(item);
            }
            operation.put("x-scenarios", scenarios);
        }
        if (endpoint.getDelayMs() > 0) {
            operation.put("x-default-delay-ms", endpoint.getDelayMs());
        }
        return operation;
    }

    private Map<String, Object> parameter(ParamDefinition param) {
        Map<String, Object> parameter = new LinkedHashMap<>();
        parameter.put("name", param.getName());
        parameter.put("in", location(param.getIn()));
        parameter.put("required", param.getIn() == ParamLocation.PATH || param.isRequired());
        if (param.getDescription() != null) {
            parameter.put("description", param.getDescription());
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", schemaType(param.getType()));
        String format = schemaFormat(param);
        if (format != null) {
            schema.put("format", format);
        }
        if (param.getPattern() != null) {
            schema.put("pattern", param.getPattern());
        }
        if (param.getMinLength() != null) {
            schema.put("minLength", param.getMinLength());
        }
        if (param.getMaxLength() != null) {
            schema.put("maxLength", param.getMaxLength());
        }
        if (param.getMin() != null) {
            schema.put("minimum", param.getMin());
        }
        if (param.getMax() != null) {
            schema.put("maximum", param.getMax());
        }
        parameter.put("schema", schema);
        if (param.getExample() != null) {
            parameter.put("example", param.getExample());
        }
        return parameter;
    }

    private Map<String, Object> requestBody(EndpointDefinition endpoint,
                                            List<ParamDefinition> jsonParams,
                                            List<ParamDefinition> formParams,
                                            List<ParamDefinition> xmlParams) {
        Map<String, Object> body = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        Map<String, Object> properties = new LinkedHashMap<>();
        List<ParamDefinition> params = !jsonParams.isEmpty()
                ? jsonParams : (!xmlParams.isEmpty() ? xmlParams : formParams);
        for (ParamDefinition param : params) {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", schemaType(param.getType()));
            String format = schemaFormat(param);
            if (format != null) {
                schema.put("format", format);
            }
            properties.put(param.getName(), schema);
            if (param.isRequired()) {
                required.add(param.getName());
            }
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        String mediaType = !jsonParams.isEmpty()
                ? "application/json"
                : (!xmlParams.isEmpty() ? "text/xml" : "application/x-www-form-urlencoded");
        body.put("required", endpoint.getRequest().isBodyRequired() || !required.isEmpty());
        body.put("content", Map.of(mediaType, Map.of("schema", schema)));
        return body;
    }

    /**
     * 目录共享的写操作与认证信息：上传/新建目录走 POST，登录成功后返回 303 重定向。
     * 只在配置打开时补充 requestBody 与额外响应，避免把只读目录写成可写。
     */
    private void directoryOperation(Map<String, Object> operation,
                                    Map<String, Object> responses,
                                    DirectoryDefinition directory) {
        Map<String, Object> extensions = new LinkedHashMap<>();
        extensions.put("upload", directory.isUpload());
        extensions.put("mkdir", directory.isMkdir());
        extensions.put("zip", directory.isZip());
        extensions.put("authRequired", directory.isAuthConfigured());
        extensions.put("maxUploadBytes", directory.getMaxUploadBytes());
        if (directory.isUpload()) {
            extensions.put("uploadStream", "POST ?action=upload&filename=<文件名>，请求体为文件字节；"
                    + "流式落盘，不受 gateway.max-body-bytes 限制，只受 maxUploadBytes 约束");
        }
        operation.put("x-directory", extensions);

        if (directory.isUpload() || directory.isMkdir()) {
            Map<String, Object> properties = new LinkedHashMap<>();
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("type", "string");
            action.put("enum", directory.isUpload() && directory.isMkdir()
                    ? List.of("upload", "mkdir") : List.of(directory.isUpload() ? "upload" : "mkdir"));
            properties.put("action", action);
            if (directory.isMkdir()) {
                properties.put("name", Map.of("type", "string", "description",
                        "新建目录名，支持 a/b/c 多级，已存在的层级会复用"));
            }
            if (directory.isUpload()) {
                Map<String, Object> file = new LinkedHashMap<>();
                file.put("type", "string");
                file.put("format", "binary");
                properties.put("file", file);
            }
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", properties);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("required", true);
            body.put("content", Map.of("multipart/form-data", Map.of("schema", schema)));
            operation.put("requestBody", body);
            responses.put("303", Map.of("description", "写操作成功，重定向回目录列表"));
        }
        if (directory.isAuthConfigured()) {
            responses.put("401", Map.of("description", "需要先登录（浏览器会收到登录页）"));
        }
    }

    private Map<String, Object> responseObject(ResponseDefinition response) {        Map<String, Object> result = new LinkedHashMap<>();
        result.put("description", "由配置生成的响应，状态码 " + response.effectiveStatus());
        Map<String, Object> content = new LinkedHashMap<>();
        if (response.hasVariants()) {
            response.getVariants().forEach((mediaType, variant) ->
                    content.put(mediaType, contentObject(variant)));
        } else {
            String mediaType = mediaType(response);
            if (mediaType != null) {
                content.put(mediaType, contentObject(response));
            }
        }
        if (!content.isEmpty()) {
            result.put("content", content);
        }
        return result;
    }

    private Map<String, Object> contentObject(ResponseDefinition response) {
        Map<String, Object> content = new LinkedHashMap<>();
        Map<String, Object> schema = new LinkedHashMap<>();
        switch (response.effectiveType()) {
            case "json", "xml" -> schema.put("type", "object");
            case "text" -> schema.put("type", "string");
            case "file" -> {
                schema.put("type", "string");
                schema.put("format", "binary");
            }
            case "directory" -> {
                schema.put("type", "string");
                schema.put("description", "目录列表 HTML 或目录内文件流");
            }
            default -> {
                // echo/redirect/empty 不声明结构
            }
        }
        if (!schema.isEmpty()) {
            content.put("schema", schema);
        }
        if (response.getBody() != null) {
            content.put("x-response-template", response.getBody());
        } else if (response.getJson() != null) {
            content.put("x-response-template", response.getJson());
        } else if (response.getXml() != null) {
            content.put("x-response-template", response.getXml());
        }
        return content;
    }

    private String mediaType(ResponseDefinition response) {
        if (response.getContentType() != null && !response.getContentType().isBlank()) {
            return stripCharset(response.getContentType());
        }
        if (response.getFile() != null && response.getFile().getContentType() != null) {
            return stripCharset(response.getFile().getContentType());
        }
        return switch (response.effectiveType()) {
            case "json" -> "application/json";
            case "xml" -> "application/xml";
            case "text" -> "text/plain";
            case "file" -> "application/octet-stream";
            case "directory" -> "text/html";
            default -> null;
        };
    }

    private String stripCharset(String contentType) {
        int index = contentType.indexOf(';');
        return index < 0 ? contentType : contentType.substring(0, index).trim();
    }

    private String location(ParamLocation location) {
        if (location == null) {
            return "query";
        }
        return switch (location) {
            case PATH -> "path";
            case HEADER -> "header";
            case COOKIE -> "cookie";
            default -> "query";
        };
    }

    private String schemaType(ParamType type) {
        if (type == null) {
            return "string";
        }
        return switch (type) {
            case INT, LONG -> "integer";
            case DOUBLE -> "number";
            case BOOLEAN -> "boolean";
            case JSON -> "object";
            default -> "string";
        };
    }

    private String schemaFormat(ParamDefinition param) {
        if (param.getFormat() != null && !param.getFormat().isBlank()) {
            return param.getFormat();
        }
        if (param.getType() == null) {
            return null;
        }
        return switch (param.getType()) {
            case INT -> "int32";
            case LONG -> "int64";
            case DOUBLE -> "double";
            case DATE -> "date";
            case DATETIME -> "date-time";
            default -> null;
        };
    }
}
