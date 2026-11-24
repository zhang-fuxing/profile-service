package com.zhangfuxing.profileservice.gateway.model;

import java.util.regex.Pattern;

/**
 * 入参声明。除校验外，解析结果还可以在响应模板中通过 {@code ${params.name}} 或 {@code ${name}} 引用。
 */
public class ParamDefinition {

    /** 参数名；JSON 来源时表示字段路径，如 {@code user.name}。 */
    private String name;

    /** 参数来源，默认 QUERY。 */
    private ParamLocation in = ParamLocation.QUERY;

    /** 是否必填。 */
    private boolean required;

    /** 缺省值（原样使用，不做占位符解析）。 */
    private String defaultValue;

    /** 数据类型，默认 STRING。 */
    private ParamType type = ParamType.STRING;

    /** 正则校验，作用于字符串形式的值。 */
    private String pattern;

    /** 日期/时间格式，仅 DATE、DATETIME 生效。 */
    private String format;

    /** 最小长度（字符串）。 */
    private Integer minLength;

    /** 最大长度（字符串）。 */
    private Integer maxLength;

    /** 最小值（数值）。 */
    private Double min;

    /** 最大值（数值）。 */
    private Double max;

    /** 校验失败时返回的 HTTP 状态码，默认 400。 */
    private Integer status;

    /** 校验失败时自定义的错误描述。 */
    private String message;

    /** 是否去除首尾空白，默认 true。 */
    private boolean trim = true;

    /** 是否敏感字段（仅用于日志/文档标注，不参与逻辑）。 */
    private boolean sensitive;

    /** 参数说明，写入访问日志与 OpenAPI。 */
    private String description;

    /** 示例值，写入 OpenAPI。 */
    private String example;

    private transient Pattern compiledPattern;

    public Pattern compiledPattern() {
        if (compiledPattern == null && pattern != null && !pattern.isBlank()) {
            compiledPattern = Pattern.compile(pattern);
        }
        return compiledPattern;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public ParamLocation getIn() {
        return in;
    }

    public void setIn(ParamLocation in) {
        this.in = in;
    }

    public boolean isRequired() {
        return required;
    }

    public void setRequired(boolean required) {
        this.required = required;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public void setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    public ParamType getType() {
        return type;
    }

    public void setType(ParamType type) {
        this.type = type;
    }

    public String getPattern() {
        return pattern;
    }

    public void setPattern(String pattern) {
        this.pattern = pattern;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public Integer getMinLength() {
        return minLength;
    }

    public void setMinLength(Integer minLength) {
        this.minLength = minLength;
    }

    public Integer getMaxLength() {
        return maxLength;
    }

    public void setMaxLength(Integer maxLength) {
        this.maxLength = maxLength;
    }

    public Double getMin() {
        return min;
    }

    public void setMin(Double min) {
        this.min = min;
    }

    public Double getMax() {
        return max;
    }

    public void setMax(Double max) {
        this.max = max;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public boolean isTrim() {
        return trim;
    }

    public void setTrim(boolean trim) {
        this.trim = trim;
    }

    public boolean isSensitive() {
        return sensitive;
    }

    public void setSensitive(boolean sensitive) {
        this.sensitive = sensitive;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getExample() {
        return example;
    }

    public void setExample(String example) {
        this.example = example;
    }
}
