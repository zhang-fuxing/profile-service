package com.example.profileservice.gateway.request;

import com.example.profileservice.gateway.config.GatewayProperties;
import com.example.profileservice.gateway.model.EndpointDefinition;
import com.example.profileservice.gateway.support.GatewayAttributes;
import com.example.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 把 Servlet 请求转换为网关上下文：一次性读取请求体（限流大小）、解析 JSON/表单、收集头与 Cookie。
 */
@Component
public class GatewayRequestContextFactory {

    private final GatewayProperties properties;

    private final ObjectMapper objectMapper;

    public GatewayRequestContextFactory(GatewayProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public GatewayRequestContext create(EndpointDefinition endpoint,
                                        HttpServletRequest request,
                                        Map<String, String> pathVariables) {
        MediaType mediaType = parseMediaType(request.getContentType());
        boolean form = mediaType != null && MediaType.APPLICATION_FORM_URLENCODED.isCompatibleWith(mediaType);
        Map<String, String> formParams = form ? firstValues(request.getParameterMap()) : Map.of();
        Charset charset = mediaType != null && mediaType.getCharset() != null
                ? mediaType.getCharset() : StandardCharsets.UTF_8;

        byte[] rawBody = null;
        if (!form && hasBody(request) && !isMultipart(mediaType)) {
            rawBody = readBody(request);
            request.setAttribute(GatewayAttributes.REQUEST_BODY, rawBody);
        }

        JsonNode json = null;
        if (isJson(mediaType) && rawBody != null && rawBody.length > 0) {
            try {
                json = objectMapper.readTree(rawBody);
            } catch (Exception ex) {
                throw new GatewayException(400, "INVALID_JSON_BODY",
                        "请求体不是合法 JSON: " + ex.getMessage());
            }
        }

        if (endpoint.getRequest().isBodyRequired()
                && (rawBody == null || rawBody.length == 0)
                && formParams.isEmpty()) {
            throw new GatewayException(400, "BODY_REQUIRED", "该接口要求请求体不能为空");
        }

        String traceId = traceId(request);
        return new GatewayRequestContext(
                endpoint,
                request,
                pathVariables,
                QueryStrings.parse(request.getQueryString()),
                headers(request),
                cookies(request),
                formParams,
                rawBody,
                charset.name(),
                json,
                traceId);
    }

    private byte[] readBody(HttpServletRequest request) {
        int limit = properties.getMaxBodyBytes();
        if (request.getContentLengthLong() > limit) {
            throw new GatewayException(413, "PAYLOAD_TOO_LARGE",
                    "请求体超过上限 " + limit + " 字节");
        }
        try {
            byte[] bytes = request.getInputStream().readNBytes(limit + 1);
            if (bytes.length > limit) {
                throw new GatewayException(413, "PAYLOAD_TOO_LARGE",
                        "请求体超过上限 " + limit + " 字节");
            }
            return bytes;
        } catch (IOException ex) {
            throw new GatewayException(400, "BODY_READ_FAILED", "读取请求体失败: " + ex.getMessage(), ex);
        }
    }

    private boolean hasBody(HttpServletRequest request) {
        if (request.getContentLengthLong() > 0) {
            return true;
        }
        String transferEncoding = request.getHeader("Transfer-Encoding");
        return transferEncoding != null && !transferEncoding.isBlank();
    }

    private boolean isMultipart(MediaType mediaType) {
        return mediaType != null && MediaType.MULTIPART_FORM_DATA.isCompatibleWith(mediaType);
    }

    private boolean isJson(MediaType mediaType) {
        return mediaType != null && (MediaType.APPLICATION_JSON.isCompatibleWith(mediaType)
                || mediaType.getSubtype().endsWith("+json"));
    }

    private MediaType parseMediaType(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return MediaType.parseMediaType(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Enumeration<String> names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            String name = names.nextElement();
            headers.putIfAbsent(name, request.getHeader(name));
        }
        return headers;
    }

    private Map<String, String> cookies(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null || cookies.length == 0) {
            return Collections.emptyMap();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Cookie cookie : cookies) {
            result.putIfAbsent(cookie.getName(), cookie.getValue());
        }
        return result;
    }

    private Map<String, String> firstValues(Map<String, String[]> parameterMap) {
        Map<String, String> result = new LinkedHashMap<>();
        if (parameterMap == null) {
            return result;
        }
        parameterMap.forEach((name, values) -> {
            if (values != null && values.length > 0) {
                result.put(name, values[0]);
            }
        });
        return result;
    }

    private String traceId(HttpServletRequest request) {
        Object attribute = request.getAttribute(GatewayAttributes.TRACE_ID);
        if (attribute instanceof String value && !value.isBlank()) {
            return value;
        }
        return "";
    }
}
