package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 代理透传配置（type=proxy）。把请求转发到真实上游，适合后端未就绪时的过渡联调。
 */
public class ProxyDefinition {

    /** 上游地址，如 http://localhost:9090；支持占位符。 */
    private String baseUrl;

    /** 上游路径；不填时沿用当前请求的路径与查询串。支持占位符。 */
    private String path;

    /** 连接/读取超时（毫秒）。 */
    private int timeoutMs = 3000;

    /** 需要透传给上游的请求头名（大小写不敏感）。Content-Type 始终透传。 */
    private List<String> forwardHeaders = new ArrayList<>();

    /** 是否把当前查询串带到上游，默认 true。 */
    private boolean forwardQuery = true;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public List<String> getForwardHeaders() {
        return forwardHeaders;
    }

    public void setForwardHeaders(List<String> forwardHeaders) {
        this.forwardHeaders = forwardHeaders == null ? new ArrayList<>() : forwardHeaders;
    }

    public boolean isForwardQuery() {
        return forwardQuery;
    }

    public void setForwardQuery(boolean forwardQuery) {
        this.forwardQuery = forwardQuery;
    }
}
