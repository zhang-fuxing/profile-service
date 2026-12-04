package com.zhangfuxing.profileservice.gateway.request;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.support.GatewayAttributes;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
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
        boolean multipart = isMultipart(mediaType);
        Map<String, String> formParams = form ? firstValues(request.getParameterMap()) : Map.of();
        Map<String, UploadedFile> files = Map.of();
        boolean multipartContent = false;
        Charset charset = mediaType != null && mediaType.getCharset() != null
                ? mediaType.getCharset() : StandardCharsets.UTF_8;

        byte[] rawBody = null;
        boolean streamingUpload = DirectoryUploadRequest.isStreaming(endpoint, request);
        if (streamingUpload) {
            // 目录上传的请求体留给 DirectoryRenderer 流式落盘，这里只记一条摘要，避免读进内存
            String summary = "[directory upload] filename=" + DirectoryUploadRequest.filename(request)
                    + ", content-length=" + request.getContentLengthLong();
            request.setAttribute(GatewayAttributes.REQUEST_BODY, summary.getBytes(StandardCharsets.UTF_8));
        } else if (multipart) {
            MultipartData data = parseMultipart(request, charset);
            formParams = data.fields();
            files = data.files();
            multipartContent = !formParams.isEmpty() || !files.isEmpty();
            request.setAttribute(GatewayAttributes.REQUEST_BODY, data.summary().getBytes(StandardCharsets.UTF_8));
        } else if (!form && hasBody(request)) {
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

        Map<String, Object> xmlRoot = null;
        if (isXml(mediaType) && rawBody != null && rawBody.length > 0) {
            try {
                xmlRoot = XmlBodyParser.parse(rawBody);
            } catch (IllegalArgumentException ex) {
                // 只有声明了 in: XML 参数的端点才把解析失败当错误，proxy/回显类端点保持原样透传
                if (declaresXmlParam(endpoint)) {
                    throw new GatewayException(400, "INVALID_XML_BODY",
                            "请求体不是合法 XML: " + ex.getMessage());
                }
            }
        }

        if (!streamingUpload
                && endpoint.getRequest().isBodyRequired()
                && (rawBody == null || rawBody.length == 0)
                && formParams.isEmpty()
                && !multipartContent) {
            throw new GatewayException(400, "BODY_REQUIRED", "该接口要求请求体不能为空");
        }

        String traceId = traceId(request);
        return new GatewayRequestContext(
                endpoint,
                request,
                pathVariables,
                QueryStrings.parse(request.getQueryString()),
                QueryStrings.parseAll(request.getQueryString()),
                headers(request),
                cookies(request),
                formParams,
                files,
                rawBody,
                charset.name(),
                json,
                xmlRoot,
                traceId);
    }

    private boolean declaresXmlParam(EndpointDefinition endpoint) {
        return endpoint.getRequest().getParams().stream()
                .anyMatch(param -> param != null
                        && param.getIn() == com.zhangfuxing.profileservice.gateway.model.ParamLocation.XML);
    }

    private MultipartData parseMultipart(HttpServletRequest request, Charset requestCharset) {
        int limit = properties.getMaxBodyBytes();
        if (request.getContentLengthLong() > limit) {
            throw new GatewayException(413, "PAYLOAD_TOO_LARGE", "请求体超过上限 " + limit + " 字节");
        }
        Map<String, String> fields = new LinkedHashMap<>();
        Map<String, UploadedFile> files = new LinkedHashMap<>();
        long total = 0;
        try {
            Collection<Part> parts = request.getParts();
            for (Part part : parts) {
                byte[] bytes = part.getInputStream().readAllBytes();
                total += bytes.length;
                if (total > limit) {
                    throw new GatewayException(413, "PAYLOAD_TOO_LARGE", "请求体超过上限 " + limit + " 字节");
                }
                String filename = part.getSubmittedFileName();
                if (filename != null && !filename.isBlank()) {
                    files.putIfAbsent(part.getName(), new UploadedFile(
                            filename, part.getContentType(), bytes.length, bytes));
                } else {
                    fields.putIfAbsent(part.getName(), new String(bytes, requestCharset));
                }
            }
        } catch (GatewayException ex) {
            throw ex;
        } catch (IllegalStateException ex) {
            throw new GatewayException(413, "PAYLOAD_TOO_LARGE",
                    "multipart 请求超过容器上限: " + ex.getMessage(), ex);
        } catch (ServletException | IOException ex) {
            throw new GatewayException(400, "MULTIPART_PARSE_FAILED",
                    "multipart 解析失败: " + ex.getMessage(), ex);
        }

        StringBuilder summary = new StringBuilder("[multipart]");
        if (!fields.isEmpty()) {
            summary.append(" fields=").append(fields.keySet());
        }
        if (!files.isEmpty()) {
            summary.append(" files=[");
            files.forEach((name, file) -> summary.append(name).append('(')
                    .append(file.filename()).append(", ").append(file.size())
                    .append(" bytes, ").append(file.contentType()).append(") "));
            summary.append(']');
        }
        return new MultipartData(fields, files, summary.toString());
    }

    private record MultipartData(Map<String, String> fields,
                                 Map<String, UploadedFile> files,
                                 String summary) {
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

    /** XML 族：text/xml、application/xml 以及 application/soap+xml 这类 +xml 子类型。 */
    private boolean isXml(MediaType mediaType) {
        return mediaType != null && (MediaType.TEXT_XML.isCompatibleWith(mediaType)
                || MediaType.APPLICATION_XML.isCompatibleWith(mediaType)
                || mediaType.getSubtype().endsWith("+xml")
                || "xml".equals(mediaType.getSubtype()));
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
