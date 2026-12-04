package com.zhangfuxing.profileservice.filetransfer.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;

/**
 * 传输模块的异常出口。
 *
 * <p>融合进 profile-service 后必须限定生效范围：{@code @RestControllerAdvice} 默认全局生效，
 * 不限定的话网关端点的错误也会被包装成 {@link ApiResult} 的 code/message 结构，
 * 破坏既有的响应契约（网关的错误体由它自己的异常处理器决定）。</p>
 */
@Slf4j
@RestControllerAdvice(basePackages = "com.zhangfuxing.profileservice.filetransfer.web")
public class GlobalExceptionHandler {

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResult<Void>> handleBiz(BizException e) {
        HttpStatus status = statusOf(e.getCode());
        if (status.is5xxServerError()) {
            log.error("业务异常: {}", e.getMessage());
        } else {
            log.warn("业务异常: {}", e.getMessage());
        }
        return ResponseEntity.status(status).body(ApiResult.fail(e.getCode(), e.getMessage()));
    }

    /**
     * 业务错误码第一段就是 HTTP 语义：404xx → 404，403xx → 403，409xx → 409，
     * 413xx → 413，429xx → 429（限流/并发超限），5xxxx → 500，其余 400。
     * 让调用方不用解析 code 就能判断"文件不存在"还是"参数错了"。
     */
    private HttpStatus statusOf(int code) {
        if (code >= 40400 && code < 40500) {
            return HttpStatus.NOT_FOUND;
        }
        if (code >= 40300 && code < 40400) {
            return HttpStatus.FORBIDDEN;
        }
        if (code >= 40900 && code < 41000) {
            return HttpStatus.CONFLICT;
        }
        if (code >= 41300 && code < 41400) {
            return HttpStatus.PAYLOAD_TOO_LARGE;
        }
        if (code >= 42900 && code < 43000) {
            return HttpStatus.TOO_MANY_REQUESTS;
        }
        // 507xx 是磁盘/存储配额不足，语义上必须给 507，不能笼统当 500
        if (code >= 50700 && code < 50800) {
            return HttpStatus.INSUFFICIENT_STORAGE;
        }
        if (code >= 50000 && code < 60000) {
            return HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return HttpStatus.BAD_REQUEST;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    public ApiResult<Void> handleTooLarge(MaxUploadSizeExceededException e) {
        log.warn("上传超限: {}", e.getMessage());
        return ApiResult.fail(41300, "文件超过服务端允许的大小上限");
    }

    @ExceptionHandler(IOException.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ApiResult<Void> handleIo(IOException e) {
        log.error("IO 异常", e);
        return ApiResult.fail(50001, "文件读写失败: " + e.getMessage());
    }

    /**
     * 路径不存在。不兜住的话会被最下面的 Exception 处理器接走，把 404 变成 500。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResult<Void>> handleNoResource(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResult.fail(40410, "接口不存在: " + e.getResourcePath()));
    }

    /**
     * 路径存在但方法不对。
     *
     * <p>上传接口里有 {@code /upload/{uploadId}} 这种通配段，于是老调用方打到已删除的
     * {@code /upload/single} 时会命中「方法不允许」而不是「路径不存在」。必须如实回 405，
     * 否则被兜底的 Exception 处理器转成 500，看起来像服务坏了。</p>
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResult<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        log.warn("方法不允许: {} {}", e.getMethod(), e.getMessage());
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResult.fail(40500, "接口不支持 " + e.getMethod() + " 方法"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResult<Void> handleIllegalArgument(IllegalArgumentException e) {
        log.warn("参数异常: {}", e.getMessage());
        return ApiResult.fail(40001, e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ApiResult<Void> handleOther(Exception e) {
        log.error("未预期异常", e);
        return ApiResult.fail(50000, "服务内部错误: " + e.getMessage());
    }
}
