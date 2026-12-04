package com.zhangfuxing.profileservice.gateway.config;

import com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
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

    /**
     * 写在 application.yml 里的数据源（连接串、账号这类环境相关配置）。
     * 与接口文件顶层的 {@code datasources} 合并，同名视为冲突。
     */
    private List<DatasourceDefinition> datasources = new ArrayList<>();

    /** 数据源查询的全局默认值，端点可逐项覆盖。 */
    private QueryDefaults datasourceDefaults = new QueryDefaults();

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

    private Fault fault = new Fault();

    private Recording recording = new Recording();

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

    public List<DatasourceDefinition> getDatasources() {
        return datasources;
    }

    public void setDatasources(List<DatasourceDefinition> datasources) {
        this.datasources = datasources == null ? new ArrayList<>() : datasources;
    }

    public QueryDefaults getDatasourceDefaults() {
        return datasourceDefaults;
    }

    public void setDatasourceDefaults(QueryDefaults datasourceDefaults) {
        this.datasourceDefaults = datasourceDefaults == null ? new QueryDefaults() : datasourceDefaults;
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

    public Fault getFault() {
        return fault;
    }

    public void setFault(Fault fault) {
        this.fault = fault == null ? new Fault() : fault;
    }

    public Recording getRecording() {
        return recording;
    }

    public void setRecording(Recording recording) {
        this.recording = recording == null ? new Recording() : recording;
    }

    /** 数据源查询的全局默认值。 */
    public static class QueryDefaults {

        /** 单次查询最多返回的行数，超出截断，避免一条 SQL 把内存打满。 */
        private int maxRows = 1000;

        /** 查询超时秒数，超时抛 504 而不是把请求线程一直挂着。 */
        private int queryTimeoutSeconds = 10;

        public int getMaxRows() {
            return maxRows;
        }

        public void setMaxRows(int maxRows) {
            this.maxRows = maxRows;
        }

        public int getQueryTimeoutSeconds() {
            return queryTimeoutSeconds;
        }

        public void setQueryTimeoutSeconds(int queryTimeoutSeconds) {
            this.queryTimeoutSeconds = queryTimeoutSeconds;
        }
    }

    /** 故障注入：按概率返回错误，或给所有接口叠加延迟；请求头可临时覆盖。 */
    public static class Fault {

        /** 错误概率 0-1，0 表示关闭。 */
        private double errorRate;

        /** 固定叠加延迟（毫秒）。 */
        private long delayMs;

        /** 注入错误时的状态码。 */
        private int status = 503;

        private String code = "FAULT_INJECTED";

        private String message = "故障注入：本次请求被模拟为失败";

        public double getErrorRate() {
            return errorRate;
        }

        public void setErrorRate(double errorRate) {
            this.errorRate = errorRate;
        }

        public long getDelayMs() {
            return delayMs;
        }

        public void setDelayMs(long delayMs) {
            this.delayMs = delayMs;
        }

        public int getStatus() {
            return status;
        }

        public void setStatus(int status) {
            this.status = status;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }
    }

    /** 请求录制配置。 */
    public static class Recording {

        private boolean enabled = true;

        /** 内存中保留的最大条数。 */
        private int maxEntries = 200;

        /** 请求体/响应体各自保留的最大字符数；<=0 表示不截断。 */
        private int maxBodyChars = 4000;

        /** 是否完整录制：忽略 max-body-chars，请求体/响应体不截断（内存占用随响应体大小增长）。 */
        private boolean fullCapture;

        /** 是否把每条录制以 JSONL 追加落盘；开启后同样不截断响应体。 */
        private boolean persistEnabled;

        /** 落盘目录，按天滚动为 requests-YYYY-MM-DD.jsonl。 */
        private String persistDir = "./recordings";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public int getMaxBodyChars() {
            return maxBodyChars;
        }

        public void setMaxBodyChars(int maxBodyChars) {
            this.maxBodyChars = maxBodyChars;
        }

        public boolean isFullCapture() {
            return fullCapture;
        }

        public void setFullCapture(boolean fullCapture) {
            this.fullCapture = fullCapture;
        }

        public boolean isPersistEnabled() {
            return persistEnabled;
        }

        public void setPersistEnabled(boolean persistEnabled) {
            this.persistEnabled = persistEnabled;
        }

        public String getPersistDir() {
            return persistDir;
        }

        public void setPersistDir(String persistDir) {
            this.persistDir = persistDir;
        }

        /** 落盘或开启完整录制时，body 不设上限。 */
        public boolean capturesEverything() {
            return fullCapture || persistEnabled;
        }

        /** 内存与 JSONL 实际生效的 body 字符上限，<=0 表示不截断。 */
        public int effectiveMaxBodyChars() {
            return capturesEverything() ? 0 : maxBodyChars;
        }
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
