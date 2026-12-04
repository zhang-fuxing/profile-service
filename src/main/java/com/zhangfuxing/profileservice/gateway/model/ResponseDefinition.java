package com.zhangfuxing.profileservice.gateway.model;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 响应定义。一次响应由 状态码 + 响应头 + 响应体类型 + 响应体内容 组成。
 *
 * <p>响应体有三种写法，按优先级选择：</p>
 * <ol>
 *     <li>{@code file}：文件流（type=file）</li>
 *     <li>{@code json} / {@code xml}：结构化数据，由框架序列化（字符串值支持占位符，整体为单个占位符时保留原始类型）</li>
 *     <li>{@code body}：字符串模板，按 type 指定的格式原样输出（json 会先做一次语法校验）</li>
 * </ol>
 */
public class ResponseDefinition {

    /** 状态码；不填时按类型取默认值（redirect=302，empty=204，其余=200）。 */
    private Integer status;

    /** 响应体类型：json | xml | text | file | directory | echo | redirect | empty | proxy。 */
    private String type = "json";

    /** 响应 Content-Type；不填时按类型/变体取默认值。 */
    private String contentType;

    /** 字符集，默认 UTF-8。 */
    private String charset = "UTF-8";

    /** 自定义响应头，值支持占位符。 */
    private Map<String, String> headers = new LinkedHashMap<>();

    /** 字符串模板响应体。 */
    private String body;

    /**
     * 模板引擎：{@code spel}（默认，走占位符 + SpEL）或 {@code freemarker}。
     * 选 freemarker 时 {@code body} 由 FreeMarker 渲染，可用 {@code <#list rows as r>} 循环结果集。
     */
    private String template = "spel";

    /** 结构化 JSON 响应体（对象/数组），字符串值支持占位符。 */
    private Object json;

    /** 结构化 XML 响应体，顶层必须是单键对象，{@code @xxx} 键表示属性。 */
    private Object xml;

    /** XML 数组使用的子元素名，默认 {@code item}。 */
    private String xmlItemName = "item";

    /** 文件流响应。 */
    private FileDefinition file;

    /** 目录共享响应（type=directory）。 */
    private DirectoryDefinition directory;

    /** 代理透传响应（type=proxy）。 */
    private ProxyDefinition proxy;

    /** 有状态 CRUD（与响应类型正交）。 */
    private StoreDefinition store;

    /** 重定向地址（type=redirect）。 */
    private String location;

    /** JSON 是否格式化输出。 */
    private boolean pretty;

    /**
     * 内容协商变体：key 为媒体类型（如 application/json），value 为具体响应定义。
     * 配置后按请求 Accept 选择，无法匹配时返回 406。
     */
    private Map<String, ResponseDefinition> variants = new LinkedHashMap<>();

    public String effectiveType() {
        return type == null || type.isBlank() ? "json" : type.trim().toLowerCase(Locale.ROOT);
    }

    public int effectiveStatus() {
        if (status != null) {
            return status;
        }
        return switch (effectiveType()) {
            case "redirect" -> 302;
            case "empty" -> 204;
            default -> 200;
        };
    }

    public boolean hasVariants() {
        return variants != null && !variants.isEmpty();
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public String getCharset() {
        return charset;
    }

    public void setCharset(String charset) {
        this.charset = charset;
    }

    public Map<String, String> getHeaders() {
        return headers;
    }

    public void setHeaders(Map<String, String> headers) {
        this.headers = headers == null ? new LinkedHashMap<>() : headers;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public String getTemplate() {
        return template;
    }

    public void setTemplate(String template) {
        this.template = template;
    }

    /** 生效的模板引擎，小写；未配置按 {@code spel} 处理。 */
    public String effectiveTemplate() {
        return template == null || template.isBlank() ? "spel" : template.trim().toLowerCase(Locale.ROOT);
    }

    /** 是否使用 FreeMarker 渲染 body。 */
    public boolean usesFreemarker() {
        return "freemarker".equals(effectiveTemplate());
    }

    public Object getJson() {
        return json;
    }

    public void setJson(Object json) {
        this.json = json;
    }

    public Object getXml() {
        return xml;
    }

    public void setXml(Object xml) {
        this.xml = xml;
    }

    public String getXmlItemName() {
        return xmlItemName == null || xmlItemName.isBlank() ? "item" : xmlItemName.trim();
    }

    public void setXmlItemName(String xmlItemName) {
        this.xmlItemName = xmlItemName;
    }

    public FileDefinition getFile() {
        return file;
    }

    public void setFile(FileDefinition file) {
        this.file = file;
    }

    public DirectoryDefinition getDirectory() {
        return directory;
    }

    public void setDirectory(DirectoryDefinition directory) {
        this.directory = directory;
    }

    public String getLocation() {
        return location;
    }

    public ProxyDefinition getProxy() {
        return proxy;
    }

    public void setProxy(ProxyDefinition proxy) {
        this.proxy = proxy;
    }

    public StoreDefinition getStore() {
        return store;
    }

    public void setStore(StoreDefinition store) {
        this.store = store;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public boolean isPretty() {
        return pretty;
    }

    public void setPretty(boolean pretty) {
        this.pretty = pretty;
    }

    public Map<String, ResponseDefinition> getVariants() {
        return variants;
    }

    public void setVariants(Map<String, ResponseDefinition> variants) {
        this.variants = variants == null ? new LinkedHashMap<>() : variants;
    }
}
