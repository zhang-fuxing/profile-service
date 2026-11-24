package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.support.ApiError;
import com.zhangfuxing.profileservice.gateway.support.GatewayAttributes;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * 容器级错误（未命中任何路由、Servlet 内部错误等）也输出统一结构。
 * 覆盖 Boot 默认的 BasicErrorController（Boot 检测到自定义 ErrorController 后自动退让）。
 */
@RestController
public class GatewayErrorController implements ErrorController {

    @RequestMapping("${server.error.path:/error}")
    public ResponseEntity<ApiError> error(HttpServletRequest request) {
        int status = 500;
        Object statusAttribute = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (statusAttribute instanceof Integer value) {
            status = value;
        }
        Object uriAttribute = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        String path = uriAttribute == null ? request.getRequestURI() : String.valueOf(uriAttribute);

        String code = switch (status) {
            case 400 -> "BAD_REQUEST";
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 413 -> "PAYLOAD_TOO_LARGE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            case 429 -> "TOO_MANY_REQUESTS";
            default -> status >= 500 ? "INTERNAL_ERROR" : "HTTP_ERROR";
        };
        String message = switch (status) {
            case 404 -> "接口不存在: " + path;
            case 405 -> "请求方法不被支持";
            default -> status >= 500 ? "服务内部错误，请根据 traceId 查询日志" : "请求无法处理";
        };
        Object traceAttribute = request.getAttribute(GatewayAttributes.TRACE_ID);
        String traceId = traceAttribute == null ? "" : String.valueOf(traceAttribute);

        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ApiError(code, message, status, path, traceId, Instant.now()));
    }
}
