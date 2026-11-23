package com.example.profileservice.gateway.web;

import com.example.profileservice.gateway.core.GatewayEndpointExecutor;
import com.example.profileservice.gateway.core.GatewayError;
import com.example.profileservice.gateway.core.RouteMatch;
import com.example.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerAdapter;
import org.springframework.web.servlet.ModelAndView;

/**
 * 与 {@link GatewayHandlerMapping} 配套的 HandlerAdapter。
 * 支持两种 handler：正常路由 {@link RouteMatch} 与路由阶段错误 {@link GatewayError}。
 */
@Component
public class GatewayHandlerAdapter implements HandlerAdapter {

    private final GatewayEndpointExecutor executor;

    private final GatewayErrorWriter errorWriter;

    public GatewayHandlerAdapter(GatewayEndpointExecutor executor, GatewayErrorWriter errorWriter) {
        this.executor = executor;
        this.errorWriter = errorWriter;
    }

    @Override
    public boolean supports(Object handler) {
        return handler instanceof RouteMatch || handler instanceof GatewayError;
    }

    @Override
    public ModelAndView handle(HttpServletRequest request,
                               HttpServletResponse response,
                               Object handler) throws Exception {
        if (handler instanceof GatewayError gatewayError) {
            errorWriter.write(request, response, gatewayError.exception());
            return null;
        }
        try {
            executor.execute((RouteMatch) handler, request, response);
        } catch (GatewayException ex) {
            errorWriter.write(request, response, ex);
        } catch (Exception ex) {
            errorWriter.writeUnexpected(request, response, ex);
        }
        return null;
    }
}
