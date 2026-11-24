package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 运行时控制：接口开关与故障注入。改动只存在内存，reload 配置不会覆盖开关。
 */
@Component
public class RuntimeControls {

    public static final String FAULT_HEADER = "X-Mock-Fault";

    public static final String DELAY_HEADER = "X-Mock-Delay-Ms";

    private final Map<String, Boolean> overrides = new ConcurrentHashMap<>();

    private volatile FaultSettings fault;

    public RuntimeControls(GatewayProperties properties) {
        GatewayProperties.Fault configured = properties.getFault();
        this.fault = new FaultSettings(configured.getErrorRate(), configured.getDelayMs(),
                configured.getStatus(), configured.getCode(), configured.getMessage());
    }

    public boolean isEnabled(String endpointId, boolean configured) {
        return overrides.getOrDefault(endpointId, configured);
    }

    public void setEnabled(String endpointId, boolean enabled) {
        overrides.put(endpointId, enabled);
    }

    public void reset(String endpointId) {
        overrides.remove(endpointId);
    }

    public Map<String, Boolean> overrides() {
        return new LinkedHashMap<>(overrides);
    }

    public FaultSettings fault() {
        return fault;
    }

    public void updateFault(double errorRate, long delayMs, int status) {
        this.fault = new FaultSettings(errorRate, delayMs, status, fault.code(), fault.message());
    }

    public void resetFault(GatewayProperties properties) {
        GatewayProperties.Fault configured = properties.getFault();
        this.fault = new FaultSettings(configured.getErrorRate(), configured.getDelayMs(),
                configured.getStatus(), configured.getCode(), configured.getMessage());
    }

    /**
     * 计算本次请求是否注入故障。请求头可强制 error / off，并额外叠加延迟。
     */
    public FaultDecision decide(HttpServletRequest request) {
        FaultSettings current = fault;
        String mode = header(request, FAULT_HEADER);
        if (mode != null && mode.equalsIgnoreCase("off")) {
            return new FaultDecision(false, 0);
        }
        long extraDelay = parseLong(header(request, DELAY_HEADER));
        boolean error = mode != null && mode.equalsIgnoreCase("error");
        if (!error && current.errorRate() > 0
                && ThreadLocalRandom.current().nextDouble() < current.errorRate()) {
            error = true;
        }
        return new FaultDecision(error, Math.max(0, current.delayMs()) + Math.max(0, extraDelay));
    }

    public GatewayException error() {
        FaultSettings current = fault;
        return new GatewayException(current.status(), current.code(), current.message());
    }

    private String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private long parseLong(String value) {
        if (value == null) {
            return 0;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    public record FaultDecision(boolean error, long delayMs) {
    }

    public record FaultSettings(double errorRate, long delayMs, int status, String code, String message) {
    }
}
