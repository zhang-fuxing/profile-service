package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.core.GatewayError;
import com.zhangfuxing.profileservice.gateway.core.RouteMatcher;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.handler.AbstractHandlerMapping;

/**
 * 自定义 HandlerMapping：只负责把请求映射到配置里的路由。
 *
 * <p>优先级高于注解式 Controller，命中配置路由的请求不会进入 Spring MVC 的
 * RequestMappingHandlerMapping；未命中则返回 null，继续交给后续映射（管理端点、/error 等）。</p>
 *
 * <p>方法/媒体类型不匹配时不在映射阶段抛异常：自定义 handler 无法被 @ControllerAdvice 接管，
 * 这里返回 {@link GatewayError} 作为 handler，由 HandlerAdapter 输出统一错误结构。</p>
 */
@Component
public class GatewayHandlerMapping extends AbstractHandlerMapping {

    private final RouteMatcher routeMatcher;

    public GatewayHandlerMapping(RouteMatcher routeMatcher) {
        this.routeMatcher = routeMatcher;
        setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
    }

    @Override
    protected Object getHandlerInternal(HttpServletRequest request) {
        try {
            return routeMatcher.match(request);
        } catch (GatewayException ex) {
            return new GatewayError(ex);
        }
    }
}
