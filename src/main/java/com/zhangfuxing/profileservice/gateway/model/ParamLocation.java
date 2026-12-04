package com.zhangfuxing.profileservice.gateway.model;

/**
 * 入参来源。配置文件中使用大写枚举名（大小写不敏感）。
 */
public enum ParamLocation {

    /** URL 查询串，如 {@code ?page=1}。重复参数取第一个值。 */
    QUERY,

    /** 路径变量，如 {@code /profiles/{id}} 中的 {@code id}。 */
    PATH,

    /** 请求头，名称大小写不敏感。 */
    HEADER,

    /** Cookie。 */
    COOKIE,

    /** JSON 请求体中的字段，支持 {@code a.b.c} 与 {@code /a/b/c} 两种写法。 */
    JSON,

    /** application/x-www-form-urlencoded 表单字段。 */
    FORM,

    /**
     * XML 请求体中的元素，支持 {@code a.b.c} 与 {@code /a/b/c} 两种写法。
     * SOAP 信封会自动下钻到 {@code Envelope/Body} 下的业务元素，因此直接写字段名即可。
     */
    XML,

    /** 原始请求体（字符串）。 */
    BODY
}
