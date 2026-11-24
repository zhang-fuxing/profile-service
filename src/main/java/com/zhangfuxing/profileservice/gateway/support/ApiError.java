package com.zhangfuxing.profileservice.gateway.support;

import java.time.Instant;

/**
 * 统一错误响应体。所有异常（含 404/405/415/406）都使用该结构，便于调用方统一处理。
 *
 * @param code    业务错误码，如 PARAM_REQUIRED / METHOD_NOT_ALLOWED
 * @param message 可读错误描述
 * @param status  HTTP 状态码
 * @param path    请求路径
 * @param traceId 链路追踪 ID
 * @param timestamp 服务器时间
 */
public record ApiError(
        String code,
        String message,
        int status,
        String path,
        String traceId,
        Instant timestamp) {
}
