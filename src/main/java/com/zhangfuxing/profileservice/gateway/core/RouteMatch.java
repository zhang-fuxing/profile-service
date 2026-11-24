package com.zhangfuxing.profileservice.gateway.core;

import java.util.Map;

/**
 * 一次命中的路由结果，同时也是 HandlerMapping 交给 HandlerAdapter 的 handler 对象。
 */
public record RouteMatch(Route route, Map<String, String> pathVariables) {
}
