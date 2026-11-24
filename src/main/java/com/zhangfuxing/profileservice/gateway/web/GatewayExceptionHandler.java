package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.support.ApiError;
import com.zhangfuxing.profileservice.gateway.support.GatewayAttributes;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Instant;
import java.util.stream.Collectors;

/**
 * 统一异常出口：所有错误都返回 {@link ApiError} 结构，调用方无需区分框架异常与业务异常。
 */
@RestControllerAdvice
public class GatewayExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);

    @ExceptionHandler(GatewayException.class)
    public ResponseEntity<ApiError> handleGatewayException(GatewayException ex,
                                                           HttpServletRequest request,
                                                           HttpServletResponse response) {
        ex.getHeaders().forEach(response::setHeader);
        return build(ex.getStatus(), ex.getCode(), ex.getMessage(), request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        if (ex.getSupportedHttpMethods() != null) {
            response.setHeader("Allow", ex.getSupportedHttpMethods().stream()
                    .map(Object::toString).collect(Collectors.joining(", ")));
        }
        return build(405, "METHOD_NOT_ALLOWED", "接口不支持 " + ex.getMethod() + " 方法", request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex,
                                                               HttpServletRequest request) {
        return build(415, "UNSUPPORTED_MEDIA_TYPE", "不支持的 Content-Type: " + ex.getContentType(), request);
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ApiError> handleMediaTypeNotAcceptable(HttpMediaTypeNotAcceptableException ex,
                                                               HttpServletRequest request) {
        return build(406, "NOT_ACCEPTABLE", "无法产生与 Accept 匹配的响应", request);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return build(404, "NOT_FOUND", "接口不存在: " + request.getRequestURI(), request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("unexpected error handled, traceId={}", traceId(request), ex);
        return build(500, "INTERNAL_ERROR", "服务内部错误，请根据 traceId 查询日志", request);
    }

    private ResponseEntity<ApiError> build(int status, String code, String message, HttpServletRequest request) {
        ApiError error = new ApiError(code, message, status, request.getRequestURI(), traceId(request), Instant.now());
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(error);
    }

    private String traceId(HttpServletRequest request) {
        Object value = request.getAttribute(GatewayAttributes.TRACE_ID);
        return value == null ? "" : String.valueOf(value);
    }
}
