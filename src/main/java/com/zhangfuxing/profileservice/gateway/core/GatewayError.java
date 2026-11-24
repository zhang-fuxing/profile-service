package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.support.GatewayException;

/**
 * 路由阶段（方法不匹配/Content-Type 不匹配/Accept 不匹配）产生的错误，
 * 作为 handler 交给 GatewayHandlerAdapter 统一输出，保证和业务异常一致的错误结构。
 */
public record GatewayError(GatewayException exception) {
}
