package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.support.ApiError;
import com.zhangfuxing.profileservice.gateway.support.GatewayAttributes;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * 在自定义 HandlerAdapter 内部直接输出错误响应。
 *
 * <p>自定义 handler 不是 HandlerMethod，@ControllerAdvice 不会生效，因此不能依赖全局异常处理器；
 * 这里统一输出 {@link ApiError}，保证配置路由与注解 Controller 的错误结构一致。</p>
 */
@Component
public class GatewayErrorWriter {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorWriter.class);

    private final ObjectMapper objectMapper;

    public GatewayErrorWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void write(HttpServletRequest request, HttpServletResponse response, GatewayException exception) {
        if (response.isCommitted()) {
            log.warn("响应已提交，无法输出错误体: {} {} code={}",
                    request.getMethod(), request.getRequestURI(), exception.getCode());
            return;
        }
        exception.getHeaders().forEach(response::setHeader);
        writeBody(request, response, exception.getStatus(), exception.getCode(), exception.getMessage());
    }

    public void writeUnexpected(HttpServletRequest request, HttpServletResponse response, Exception exception) {
        log.error("gateway 执行失败, traceId={}", traceId(request), exception);
        if (response.isCommitted()) {
            return;
        }
        writeBody(request, response, 500, "INTERNAL_ERROR", "服务内部错误，请根据 traceId 查询日志");
    }

    private void writeBody(HttpServletRequest request,
                           HttpServletResponse response,
                           int status,
                           String code,
                           String message) {
        try {
            response.setStatus(status);
            response.setContentType("application/json;charset=UTF-8");
            ApiError error = new ApiError(code, message, status, request.getRequestURI(), traceId(request), Instant.now());
            byte[] body = objectMapper.writeValueAsString(error).getBytes(StandardCharsets.UTF_8);
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
            response.flushBuffer();
        } catch (IOException ex) {
            log.warn("写出错误响应失败: {}", ex.getMessage());
        }
    }

    private String traceId(HttpServletRequest request) {
        Object value = request.getAttribute(GatewayAttributes.TRACE_ID);
        return value == null ? "" : String.valueOf(value);
    }
}
