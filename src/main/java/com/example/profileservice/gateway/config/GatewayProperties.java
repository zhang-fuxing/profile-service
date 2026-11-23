package com.example.profileservice.gateway.config;

import com.example.profileservice.gateway.model.EndpointDefinition;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 网关全局配置，前缀 {@code gateway}。
 *
 * <p>配置来源分两层：{@code application.yml} 里的全局项 + {@code endpoint-files} 指向的接口描述文件。
 * 接口描述文件可以在版本库中按业务域拆分，由不同同学维护。</p>
 */
@ConfigurationProperties(prefix = "gateway")
public class GatewayProperties {

    /** 管理端点前缀（接口清单、热加载、OpenAPI、健康检查）。 */
    private String adminPath = "/__gateway";

    /** 是否启用管理端点。 */
    private boolean adminEnabled = true;

    /** 管理端点令牌；为空表示不校验（仅建议本地/测试环境为空）。 */
    private String adminToken = "";

    /**
     * 接口描述文件位置，支持 Spring Resource 通配符：
     * {@code classpath:gateway/endpoints/*.yml}、{@code file:./config/*.yml}。
     */
    private List<String> endpointFiles = new ArrayList<>();

    /** 直接写在 application.yml 里的接口（少量接口时更方便）。 */
    private List<EndpointDefinition> endpoints = new ArrayList<>();

    /** 配置校验失败时是否阻止启动，默认 true。 */
    private boolean failFast = true;

    /** 占位符解析不到值时是否报错，默认 true（避免拼写错误静默返回空串）。 */
    private boolean strictPlaceholders = true;

    /** Accept 与 produces 不匹配时是否返回 406，默认 true。 */
    private boolean strictContentNegotiation = true;

    /** 请求体最大字节数，超出返回 413。 */
    private int maxBodyBytes = 2 * 1024 * 1024;

    /** 自动热加载检查间隔（秒）；0 表示关闭，只允许手动调用 reload。 */
    private int reloadIntervalSeconds;

    private AccessLog accessLog = new AccessLog();

    private Cors cors = new Cors();

    private ApiInfo apiInfo = new ApiInfo();

    public String getAdminPath() {
        String path = adminPath == null || adminPath.isBlank() ? "/__gateway" : adminPath.trim();
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    public void setAdminPath(String adminPath) {
        this.adminPath = adminPath;
    }

    public boolean isAdminEnabled() {
        return adminEnabled;
    }

    public void setAdminEnabled(boolean adminEnabled) {
        this.adminEnabled = adminEnabled;
    }

    public String getAdminToken() {
        return adminToken;
    }

    public void setAdminToken(String adminToken) {
        this.adminToken = adminToken;
    }

    public List<String> getEndpointFiles() {
        return endpointFiles;
    }

    public void setEndpointFiles(List<String> endpointFiles) {
        this.endpointFiles = endpointFiles == null ? new ArrayList<>() : endpointFiles;
    }

    public List<EndpointDefinition> getEndpoints() {
        return endpoints;
    }

    public void setEndpoints(List<EndpointDefinition> endpoints) {
        this.endpoints = endpoints == null ? new ArrayList<>() : endpoints;
    }

    public boolean isFailFast() {
        return failFast;
    }

    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }

    public boolean isStrictPlaceholders() {
        return strictPlaceholders;
    }

    public void setStrictPlaceholders(boolean strictPlaceholders) {
        this.strictPlaceholders = strictPlaceholders;
    }

    public boolean isStrictContentNegotiation() {
        return strictContentNegotiation;
    }

    public void setStrictContentNegotiation(boolean strictContentNegotiation) {
        this.strictContentNegotiation = strictContentNegotiation;
    }

    public int getMaxBodyBytes() {
        return maxBodyBytes;
    }

    public void setMaxBodyBytes(int maxBodyBytes) {
        this.maxBodyBytes = maxBodyBytes;
    }

    public int getReloadIntervalSeconds() {
        return reloadIntervalSeconds;
    }

    public void setReloadIntervalSeconds(int reloadIntervalSeconds) {
        this.reloadIntervalSeconds = reloadIntervalSeconds;
    }

    public AccessLog getAccessLog() {
        return accessLog;
    }

    public void setAccessLog(AccessLog accessLog) {
        this.accessLog = accessLog == null ? new AccessLog() : accessLog;
    }

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors == null ? new Cors() : cors;
    }

    public ApiInfo getApiInfo() {
        return apiInfo;
    }

    public void setApiInfo(ApiInfo apiInfo) {
        this.apiInfo = apiInfo == null ? new ApiInfo() : apiInfo;
    }

    /** 访问日志配置。 */
    public static class AccessLog {

        private boolean enabled = true;

        /** 超过该耗时以 WARN 级别打印，便于发现慢接口。 */
        private long slowThresholdMs = 800;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getSlowThresholdMs() {
            return slowThresholdMs;
        }

        public void setSlowThresholdMs(long slowThresholdMs) {
            this.slowThresholdMs = slowThresholdMs;
        }
    }

    /** 跨域配置，默认放开全部来源，便于前端/Postman 联调。 */
    public static class Cors {

        private List<String> allowedOrigins = new ArrayList<>(List.of("*"));

        private List<String> allowedMethods = new ArrayList<>(
                List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"));

        private List<String> allowedHeaders = new ArrayList<>(List.of("*"));

        private List<String> exposedHeaders = new ArrayList<>(List.of("X-Trace-Id", "X-Endpoint"));

        private boolean allowCredentials;

        private long maxAge = 3600;

        public List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins == null ? new ArrayList<>() : allowedOrigins;
        }

        public List<String> getAllowedMethods() {
            return allowedMethods;
        }

        public void setAllowedMethods(List<String> allowedMethods) {
            this.allowedMethods = allowedMethods == null ? new ArrayList<>() : allowedMethods;
        }

        public List<String> getAllowedHeaders() {
            return allowedHeaders;
        }

        public void setAllowedHeaders(List<String> allowedHeaders) {
            this.allowedHeaders = allowedHeaders == null ? new ArrayList<>() : allowedHeaders;
        }

        public List<String> getExposedHeaders() {
            return exposedHeaders;
        }

        public void setExposedHeaders(List<String> exposedHeaders) {
            this.exposedHeaders = exposedHeaders == null ? new ArrayList<>() : exposedHeaders;
        }

        public boolean isAllowCredentials() {
            return allowCredentials;
        }

        public void setAllowCredentials(boolean allowCredentials) {
            this.allowCredentials = allowCredentials;
        }

        public long getMaxAge() {
            return maxAge;
        }

        public void setMaxAge(long maxAge) {
            this.maxAge = maxAge;
        }
    }

    /** OpenAPI 文档信息。 */
    public static class ApiInfo {

        private String title = "profile-service gateway";

        private String version = "1.0.0";

        private String description = "配置驱动的 HTTP 接口服务";

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }

        public String getDescription() {
            return description;
        }

        public void setDescription(String description) {
            this.description = description;
        }
    }
}
