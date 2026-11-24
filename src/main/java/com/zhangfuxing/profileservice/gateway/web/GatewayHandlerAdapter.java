package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.core.GatewayEndpointExecutor;
import com.zhangfuxing.profileservice.gateway.core.GatewayError;
import com.zhangfuxing.profileservice.gateway.core.RequestRecorder;
import com.zhangfuxing.profileservice.gateway.core.RouteMatch;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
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

    private final RequestRecorder recorder;

    private final GatewayProperties properties;

    public GatewayHandlerAdapter(GatewayEndpointExecutor executor,
                                 GatewayErrorWriter errorWriter,
                                 RequestRecorder recorder,
                                 GatewayProperties properties) {
        this.executor = executor;
        this.errorWriter = errorWriter;
        this.recorder = recorder;
        this.properties = properties;
    }

    @Override
    public boolean supports(Object handler) {
        return handler instanceof RouteMatch || handler instanceof GatewayError;
    }

    @Override
    public ModelAndView handle(HttpServletRequest request,
                               HttpServletResponse response,
                               Object handler) throws Exception {
        BoundedResponseCapture capture = null;
        HttpServletResponse target = response;
        if (recorder.isEnabled()) {
            int captureLimit = properties.getRecording().capturesEverything()
                    ? 0
                    : Math.max(1024, properties.getRecording().getMaxBodyChars() * 2);
            capture = new BoundedResponseCapture(response, captureLimit);
            target = capture;
        }
        try {
            if (handler instanceof GatewayError gatewayError) {
                errorWriter.write(request, target, gatewayError.exception());
                return null;
            }
            try {
                executor.execute((RouteMatch) handler, request, target);
            } catch (GatewayException ex) {
                errorWriter.write(request, target, ex);
            } catch (Exception ex) {
                errorWriter.writeUnexpected(request, target, ex);
            }
            return null;
        } finally {
            if (capture != null) {
                recorder.record(request, response, capture);
            }
        }
    }
}

