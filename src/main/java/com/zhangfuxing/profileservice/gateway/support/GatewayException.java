package com.zhangfuxing.profileservice.gateway.support;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 网关统一异常：携带 HTTP 状态、业务错误码与需要回写的响应头。
 */
public class GatewayException extends RuntimeException {

    private final int status;

    private final String code;

    private final Map<String, String> headers;

    public GatewayException(int status, String code, String message) {
        this(status, code, message, Map.of(), null);
    }

    public GatewayException(int status, String code, String message, Map<String, String> headers) {
        this(status, code, message, headers, null);
    }

    public GatewayException(int status, String code, String message, Throwable cause) {
        this(status, code, message, Map.of(), cause);
    }

    public GatewayException(int status, String code, String message, Map<String, String> headers, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
        this.headers = headers == null ? new LinkedHashMap<>() : headers;
    }

    public int getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public Map<String, String> getHeaders() {
        return headers;
    }
}
