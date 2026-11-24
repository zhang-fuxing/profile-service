package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.support.GatewayAttributes;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 链路追踪与访问日志：
 * <ul>
 *     <li>从 {@code X-Request-Id} 继承 traceId（校验字符集与长度，防止日志注入）</li>
 *     <li>回写 {@code X-Trace-Id}，并放入 MDC，日志模板可直接引用 %X{traceId}</li>
 *     <li>请求结束后打印方法、路径、状态、耗时、命中接口；超过阈值用 WARN</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_HEADER = "X-Trace-Id";

    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private static final Logger log = LoggerFactory.getLogger(TraceIdFilter.class);

    private static final Pattern VALID_TRACE = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final GatewayProperties properties;

    public TraceIdFilter(GatewayProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId = resolveTraceId(request);
        long startNanos = System.nanoTime();
        request.setAttribute(GatewayAttributes.TRACE_ID, traceId);
        request.setAttribute(GatewayAttributes.START_NANOS, startNanos);
        response.setHeader(TRACE_HEADER, traceId);
        MDC.put("traceId", traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            long costMillis = (System.nanoTime() - startNanos) / 1_000_000;
            if (properties.getAccessLog().isEnabled()) {
                Object endpointId = request.getAttribute(GatewayAttributes.ENDPOINT_ID);
                String message = "{} {} -> {} ({}ms) endpoint={} client={}";
                Object[] arguments = {
                        request.getMethod(),
                        request.getRequestURI(),
                        response.getStatus(),
                        costMillis,
                        endpointId == null ? "-" : endpointId,
                        request.getRemoteAddr()
                };
                if (costMillis >= properties.getAccessLog().getSlowThresholdMs()) {
                    log.warn(message, arguments);
                } else {
                    log.info(message, arguments);
                }
            }
            MDC.remove("traceId");
        }
    }

    private String resolveTraceId(HttpServletRequest request) {
        String incoming = request.getHeader(REQUEST_ID_HEADER);
        if (incoming != null && VALID_TRACE.matcher(incoming).matches()) {
            return incoming;
        }
        return UUID.randomUUID().toString().replace("-", "");
    }
}
