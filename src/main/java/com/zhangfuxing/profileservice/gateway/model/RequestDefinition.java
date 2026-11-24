package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 请求侧声明：入参、必填请求头。
 */
public class RequestDefinition {

    /** 入参声明列表。 */
    private List<ParamDefinition> params = new ArrayList<>();

    /**
     * 必填请求头快捷写法，等价于声明 {@code in: HEADER, required: true} 的参数。
     * 适用于只做「有没有签名头」这类简单校验的场景。
     */
    private List<String> requiredHeaders = new ArrayList<>();

    /** 是否要求请求体非空。 */
    private boolean bodyRequired;

    public List<ParamDefinition> getParams() {
        return params;
    }

    public void setParams(List<ParamDefinition> params) {
        this.params = params == null ? new ArrayList<>() : params;
    }

    public List<String> getRequiredHeaders() {
        return requiredHeaders;
    }

    public void setRequiredHeaders(List<String> requiredHeaders) {
        this.requiredHeaders = requiredHeaders == null ? new ArrayList<>() : requiredHeaders;
    }

    public boolean isBodyRequired() {
        return bodyRequired;
    }

    public void setBodyRequired(boolean bodyRequired) {
        this.bodyRequired = bodyRequired;
    }
}
