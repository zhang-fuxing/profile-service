package com.zhangfuxing.profileservice.gateway.model;

/**
 * 入参数据类型。解析成功后参数会以对应的 Java 类型放入参数表，
 * 因此在结构化 JSON 响应中使用 {@code "${params.xxx}"} 时能保持数字/布尔类型。
 */
public enum ParamType {

    STRING,

    INT,

    LONG,

    DOUBLE,

    /** true/1/yes/on 与 false/0/no/off。 */
    BOOLEAN,

    /** 日期，默认 ISO(yyyy-MM-dd)，可用 {@code format} 指定。 */
    DATE,

    /** 日期时间，默认 ISO(yyyy-MM-dd'T'HH:mm:ss)。 */
    DATETIME,

    /** 解析为 JsonNode，可用于透传数组/对象。 */
    JSON
}
