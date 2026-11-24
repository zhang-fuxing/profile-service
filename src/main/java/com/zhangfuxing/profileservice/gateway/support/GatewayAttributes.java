package com.zhangfuxing.profileservice.gateway.support;

/**
 * 请求属性名常量，用于过滤器与执行器之间传递链路信息。
 */
public final class GatewayAttributes {

    public static final String TRACE_ID = "gateway.traceId";

    public static final String ENDPOINT_ID = "gateway.endpointId";

    public static final String START_NANOS = "gateway.startNanos";

    public static final String REQUEST_BODY = "gateway.requestBody";

    private GatewayAttributes() {
    }
}
