package com.zhangfuxing.profileservice.filetransfer.common;

import lombok.Data;

/**
 * 统一响应体。
 */
@Data
public class ApiResult<T> {

    /** 0 表示成功，非 0 为业务错误码 */
    private int code;
    private String message;
    private T data;

    public static <T> ApiResult<T> ok(T data) {
        ApiResult<T> result = new ApiResult<>();
        result.setCode(0);
        result.setMessage("ok");
        result.setData(data);
        return result;
    }

    public static <T> ApiResult<T> fail(int code, String message) {
        ApiResult<T> result = new ApiResult<>();
        result.setCode(code);
        result.setMessage(message);
        return result;
    }
}
