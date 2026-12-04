package com.zhangfuxing.profileservice.gateway.request;

import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次请求的只读上下文：路径变量、查询串、请求头、Cookie、表单、请求体与已解析的入参。
 */
public final class GatewayRequestContext {

    private final EndpointDefinition endpoint;

    private final HttpServletRequest request;

    private final Map<String, String> pathVariables;

    private final Map<String, String> query;

    private final Map<String, java.util.List<String>> queryValues;

    private final Map<String, UploadedFile> files;

    private final Map<String, String> headers;

    private final Map<String, String> cookies;

    private final Map<String, String> form;

    private final byte[] rawBody;

    private final String bodyCharset;

    private final JsonNode json;

    /** XML 请求体解析出的参数根（SOAP 场景已下钻到 Body 下的业务元素）。 */
    private final Map<String, Object> xmlRoot;

    private final String traceId;

    private final Map<String, Object> params = new LinkedHashMap<>();

    private final Map<String, Object> storeValues = new LinkedHashMap<>();

    /** 数据源查询结果：rows / row / count / truncated；未声明查询时为空。 */
    private final Map<String, Object> resultSetValues = new LinkedHashMap<>();

    public GatewayRequestContext(EndpointDefinition endpoint,
                                 HttpServletRequest request,
                                 Map<String, String> pathVariables,
                                 Map<String, String> query,
                                 Map<String, java.util.List<String>> queryValues,
                                 Map<String, String> headers,
                                 Map<String, String> cookies,
                                 Map<String, String> form,
                                 Map<String, UploadedFile> files,
                                 byte[] rawBody,
                                 String bodyCharset,
                                 JsonNode json,
                                 Map<String, Object> xmlRoot,
                                 String traceId) {
        this.endpoint = endpoint;
        this.request = request;
        this.pathVariables = pathVariables;
        this.query = query;
        this.queryValues = queryValues;
        this.files = files;
        this.headers = headers;
        this.cookies = cookies;
        this.form = form;
        this.rawBody = rawBody;
        this.bodyCharset = bodyCharset;
        this.json = json;
        this.xmlRoot = xmlRoot;
        this.traceId = traceId;
    }

    public EndpointDefinition endpoint() {
        return endpoint;
    }

    public HttpServletRequest request() {
        return request;
    }

    public Map<String, String> pathVariables() {
        return pathVariables;
    }

    public Map<String, String> query() {
        return query;
    }

    /** 同名查询参数的完整取值列表。 */
    public Map<String, java.util.List<String>> queryValues() {
        return queryValues;
    }

    /** multipart 上传的文件，key 为表单字段名。 */
    public Map<String, UploadedFile> files() {
        return files;
    }

    public Map<String, String> headers() {
        return headers;
    }

    public Map<String, String> cookies() {
        return cookies;
    }

    public Map<String, String> form() {
        return form;
    }

    public byte[] rawBody() {
        return rawBody;
    }

    public String rawBodyText() {
        if (rawBody == null) {
            return null;
        }
        return new String(rawBody, java.nio.charset.Charset.forName(bodyCharset));
    }

    public JsonNode json() {
        return json;
    }

    /** XML 请求体的参数根；非 XML 请求或解析被跳过时为 {@code null}。 */
    public Map<String, Object> xmlRoot() {
        return xmlRoot;
    }

    public String traceId() {
        return traceId;
    }

    /** 已解析的入参表，key 为配置里的参数名。 */
    public Map<String, Object> params() {
        return params;
    }

    /** 有状态 CRUD 的结果：item / items / count。 */
    public Map<String, Object> storeValues() {
        return storeValues;
    }

    /**
     * 数据源查询结果：{@code rows}（List&lt;Map&gt;）、{@code row}（首行）、
     * {@code count}（行数）、{@code truncated}（是否被 max-rows 截断）。
     */
    public Map<String, Object> resultSetValues() {
        return resultSetValues;
    }

    /**
     * 按来源读取原始字符串值；不存在返回 null。
     */
    public String stringValue(String source, String key) {
        if (source == null || key == null) {
            return null;
        }
        return switch (source.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "query" -> query.get(key);
            case "path" -> pathVariables.get(key);
            case "header" -> headers.get(key);
            case "cookie" -> cookies.get(key);
            case "form" -> form.get(key);
            case "json" -> JsonPathLite.readAsText(json, key);
            case "xml" -> XmlPathLite.readAsText(xmlRoot, key);
            case "body" -> rawBodyText();
            default -> null;
        };
    }

    public String stringValue(com.zhangfuxing.profileservice.gateway.model.ParamLocation location, String key) {
        if (location == null || key == null) {
            return null;
        }
        return switch (location) {
            case PATH -> pathVariables.get(key);
            case QUERY -> query.get(key);
            case HEADER -> headers.get(key);
            case COOKIE -> cookies.get(key);
            case FORM -> form.get(key);
            case JSON -> JsonPathLite.readAsText(json, key);
            case XML -> XmlPathLite.readAsText(xmlRoot, key);
            case BODY -> rawBodyText();
        };
    }

    /**
     * 按来源读取「生效值」：已声明参数优先返回解析后的值（含默认值与类型转换）；
     * 已声明但本次未传的可选参数返回空串，避免模板里因可选参数缺失而报 500。
     */
    public Object effectiveValue(com.zhangfuxing.profileservice.gateway.model.ParamLocation location, String name) {
        if (location == null || name == null) {
            return null;
        }
        if (isDeclaredAt(location, name)) {
            Object value = params.get(name);
            return value == null ? "" : value;
        }
        return switch (location) {
            case PATH -> pathVariables.get(name);
            case QUERY -> query.get(name);
            case HEADER -> headers.get(name);
            case COOKIE -> cookies.get(name);
            case FORM -> form.get(name);
            case JSON -> JsonPathLite.readAsText(json, name);
            case XML -> XmlPathLite.readAsText(xmlRoot, name);
            case BODY -> rawBodyText();
        };
    }

    /** 已声明参数的生效值；未声明返回 null。 */
    public Object declaredValue(String name) {
        if (name == null || !isDeclaredParam(name)) {
            return null;
        }
        Object value = params.get(name);
        return value == null ? "" : value;
    }

    public boolean isDeclaredParam(String name) {
        if (name == null) {
            return false;
        }
        for (com.zhangfuxing.profileservice.gateway.model.ParamDefinition param : endpoint.getRequest().getParams()) {
            if (name.equals(param.getName())) {
                return true;
            }
        }
        return false;
    }

    /** 该名称是否声明为 HEADER 来源的入参。 */
    public boolean isDeclaredHeader(String name) {
        if (name == null) {
            return false;
        }
        for (com.zhangfuxing.profileservice.gateway.model.ParamDefinition param : endpoint.getRequest().getParams()) {
            if (param.getIn() == com.zhangfuxing.profileservice.gateway.model.ParamLocation.HEADER
                    && name.equals(param.getName())) {
                return true;
            }
        }
        return false;
    }

    private boolean isDeclaredAt(com.zhangfuxing.profileservice.gateway.model.ParamLocation location, String name) {
        for (com.zhangfuxing.profileservice.gateway.model.ParamDefinition param : endpoint.getRequest().getParams()) {
            if (location == param.getIn() && name.equals(param.getName())) {
                return true;
            }
        }
        return false;
    }
}
