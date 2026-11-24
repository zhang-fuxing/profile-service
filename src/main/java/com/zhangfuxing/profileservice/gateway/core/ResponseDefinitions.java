package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 响应定义合并：变体只描述「差异部分」，公共状态码/响应头/字符集从外层继承。
 */
public final class ResponseDefinitions {

    private ResponseDefinitions() {
    }

    public static ResponseDefinition inherit(ResponseDefinition base, ResponseDefinition variant) {
        if (base == null) {
            return variant;
        }
        ResponseDefinition result = new ResponseDefinition();
        result.setType(variant.getType());
        result.setStatus(variant.getStatus() != null ? variant.getStatus() : base.getStatus());
        result.setContentType(variant.getContentType() != null ? variant.getContentType() : base.getContentType());
        if (variant.getCharset() != null && !variant.getCharset().isBlank()) {
            result.setCharset(variant.getCharset());
        } else {
            result.setCharset(base.getCharset());
        }
        Map<String, String> headers = new LinkedHashMap<>(base.getHeaders());
        headers.putAll(variant.getHeaders());
        result.setHeaders(headers);
        result.setBody(variant.getBody());
        result.setJson(variant.getJson());
        result.setXml(variant.getXml());
        result.setXmlItemName(variant.getXmlItemName());
        result.setFile(variant.getFile());
        result.setProxy(variant.getProxy());
        result.setStore(variant.getStore());
        result.setLocation(variant.getLocation());
        result.setPretty(variant.isPretty() || base.isPretty());
        return result;
    }
}
