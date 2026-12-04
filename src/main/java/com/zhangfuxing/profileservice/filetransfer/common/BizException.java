package com.zhangfuxing.profileservice.filetransfer.common;

import lombok.Getter;

/**
 * 业务异常，统一携带错误码，由全局异常处理器转成 HTTP 400。
 */
@Getter
public class BizException extends RuntimeException {

    private final int code;

    public BizException(String message) {
        this(40000, message);
    }

    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }
}
