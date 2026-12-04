package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.admin.RequestReplayService;
import com.zhangfuxing.profileservice.gateway.admin.SpecImporter;
import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.core.GatewayRegistry;
import com.zhangfuxing.profileservice.gateway.core.RequestArchive;
import com.zhangfuxing.profileservice.gateway.core.RequestRecorder;
import com.zhangfuxing.profileservice.gateway.core.RuntimeControls;
import com.zhangfuxing.profileservice.gateway.core.StateStore;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamDefinition;
import com.zhangfuxing.profileservice.gateway.model.ScenarioDefinition;
import com.zhangfuxing.profileservice.gateway.openapi.OpenApiBuilder;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import com.zhangfuxing.profileservice.gateway.support.ReplayConfigGenerator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端点：接口清单、热加载、OpenAPI、健康检查。
 *
 * <p>建议只在开发/测试环境开启；生产可通过 {@code gateway.admin-token} 或
 * {@code gateway.admin-enabled=false} 关闭。</p>
 */
@RestController
@RequestMapping("${gateway.admin-path:/__gateway}")
@ConditionalOnProperty(prefix = "gateway", name = "admin-enabled", matchIfMissing = true)
public class GatewayAdminController {

    private static final Logger log = LoggerFactory.getLogger(GatewayAdminController.class);

    /** 传输模块总开关：关闭时管理台不显示控制台入口 */
    @Value("${modules.transfer.enabled:false}")
    private boolean transferEnabled;

    /** 传输模块自带控制台的开关 */
    @Value("${file.storage.console.enabled:false}")
    private boolean transferConsoleEnabled;

    /** 传输模块挂载前缀，控制台入口要跟着它走 */
    @Value("${transfer.web.prefix:/transfer}")
    private String transferPrefix;

    private final AdminAuthService authService;

    private final EndpointConfigFileService configFileService;

    private final GatewayRegistry registry;

    private final GatewayProperties properties;

    private final OpenApiBuilder openApiBuilder;

    private final RuntimeControls runtimeControls;

    private final RequestRecorder requestRecorder;

    private final RequestArchive requestArchive;

    private final StateStore stateStore;

    private final SpecImporter specImporter;

    private final RequestReplayService replayService;

    private final com.zhangfuxing.profileservice.gateway.db.DatasourceRegistry datasourceRegistry;

    public GatewayAdminController(AdminAuthService authService,
                                  EndpointConfigFileService configFileService,
                                  GatewayRegistry registry,
                                  GatewayProperties properties,
                                  OpenApiBuilder openApiBuilder,
                                  RuntimeControls runtimeControls,
                                  RequestRecorder requestRecorder,
                                  RequestArchive requestArchive,
                                  StateStore stateStore,
                                  SpecImporter specImporter,
                                  RequestReplayService replayService,
                                  com.zhangfuxing.profileservice.gateway.db.DatasourceRegistry datasourceRegistry) {
        this.authService = authService;
        this.configFileService = configFileService;
        this.registry = registry;
        this.properties = properties;
        this.openApiBuilder = openApiBuilder;
        this.runtimeControls = runtimeControls;
        this.requestRecorder = requestRecorder;
        this.requestArchive = requestArchive;
        this.stateStore = stateStore;
        this.specImporter = specImporter;
        this.replayService = replayService;
        this.datasourceRegistry = datasourceRegistry;
    }

    @GetMapping("/session")
    public Map<String, Object> session(HttpServletRequest request) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("required", authService.required());
        result.put("authenticated", authService.isAuthenticated(request));
        return result;
    }

    @PostMapping("/session")
    public Map<String, Object> login(
            @RequestHeader(value = AdminAuthService.TOKEN_HEADER, required = false) String token,
            HttpServletRequest request,
            HttpServletResponse response) {
        authService.verifyToken(token);
        String sessionId = authService.createSession();
        if (sessionId != null) {
            ResponseCookie cookie = ResponseCookie.from(AdminAuthService.SESSION_COOKIE, sessionId)
                    .httpOnly(true)
                    .sameSite("Strict")
                    .path(properties.getAdminPath())
                    .maxAge(AdminAuthService.SESSION_TTL)
                    .secure(request.isSecure())
                    .build();
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("authenticated", true);
        result.put("required", authService.required());
        return result;
    }

    @DeleteMapping("/session")
    public Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        authService.invalidate(authService.sessionId(request));
        ResponseCookie cookie = ResponseCookie.from(AdminAuthService.SESSION_COOKIE, "")
                .httpOnly(true)
                .sameSite("Strict")
                .path(properties.getAdminPath())
                .maxAge(0)
                .secure(request.isSecure())
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("authenticated", false);
        return result;
    }

    @GetMapping("/config-files")
    public Map<String, Object> configFiles() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("files", configFileService.list());
        return result;
    }

    @GetMapping("/config-files/{name}")
    public EndpointConfigFileService.ConfigFileContent configFile(
            @PathVariable("name") String name) {
        return configFileService.read(name);
    }

    @GetMapping("/config-files/{name}/history")
    public Map<String, Object> configHistory(@PathVariable("name") String name) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("file", name);
        result.put("history", configFileService.history(name));
        return result;
    }

    @GetMapping("/config-files/{name}/history/{id}")
    public EndpointConfigFileService.ConfigHistoryContent configHistoryContent(
            @PathVariable("name") String name,
            @PathVariable("id") String id) {
        return configFileService.historyContent(name, id);
    }

    @PostMapping("/config-files/{name}/history/{id}/rollback")
    public EndpointConfigFileService.SaveResult rollbackConfig(
            @PathVariable("name") String name,
            @PathVariable("id") String id) {
        return configFileService.rollback(name, id);
    }

    @PostMapping(value = "/config-files/{name}/validate",
            consumes = MediaType.TEXT_PLAIN_VALUE)
    public EndpointConfigFileService.ValidationResult validateConfigFile(
            @PathVariable("name") String name,
            @RequestBody String content) {
        return configFileService.validate(name, content);
    }

    @PutMapping(value = "/config-files/{name}",
            consumes = MediaType.TEXT_PLAIN_VALUE)
    public EndpointConfigFileService.SaveResult saveConfigFile(
            @PathVariable("name") String name,
            @RequestBody String content) {
        return configFileService.save(name, content);
    }

    @PostMapping(value = "/import/preview", consumes = MediaType.TEXT_PLAIN_VALUE)
    public SpecImporter.ImportResult importPreview(
            @RequestParam(name = "format", defaultValue = "auto") String format,
            @RequestParam(name = "baseUrl", required = false) String baseUrl,
            @RequestBody String content) {
        return specImporter.preview(content, format, baseUrl);
    }

    @GetMapping("/endpoints")
    public Map<String, Object> endpoints() {
        GatewayRegistry.Snapshot snapshot = registry.snapshot();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("endpointCount", snapshot.endpoints().size());
        result.put("routeCount", snapshot.routes().size());
        result.put("loadedAt", snapshot.loadedAt() == null ? "" : snapshot.loadedAt().toString());
        result.put("loadMillis", snapshot.loadMillis());
        result.put("sources", snapshot.sources());
        result.put("warnings", snapshot.warnings());
        List<Map<String, Object>> items = new ArrayList<>();
        for (EndpointDefinition endpoint : snapshot.endpoints()) {
            items.add(describe(endpoint, snapshot.endpointSources().get(endpoint.getId())));
        }
        result.put("endpoints", items);
        return result;
    }

    /**
     * 数据源列表与连接池状态；返回体不含账号密码，URL 已按需要由前端展示。
     */
    @GetMapping("/datasources")
    public Map<String, Object> datasources() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<com.zhangfuxing.profileservice.gateway.db.DatasourceRegistry.Status> pools =
                datasourceRegistry.status();
        result.put("datasourceCount", pools.size());
        result.put("datasources", pools);
        return result;
    }

    @PostMapping("/reload")
    public ResponseEntity<Map<String, Object>> reload() {
        try {
            GatewayRegistry.Snapshot snapshot = registry.reload();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("reloaded", true);
            result.put("endpointCount", snapshot.endpoints().size());
            result.put("routeCount", snapshot.routes().size());
            result.put("costMillis", snapshot.loadMillis());
            result.put("loadedAt", snapshot.loadedAt() == null ? "" : snapshot.loadedAt().toString());
            result.put("sources", snapshot.sources());
            result.put("warnings", snapshot.warnings());
            return ResponseEntity.ok(result);
        } catch (Exception ex) {
            log.error("gateway reload failed: {}", ex.getMessage());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("reloaded", false);
            result.put("message", "配置校验失败，继续使用旧配置");
            result.put("detail", ex.getMessage());
            return ResponseEntity.badRequest().body(result);
        }
    }

    @GetMapping("/openapi.json")
    public Map<String, Object> openapi() {
        return openApiBuilder.build(registry.snapshot());
    }

    @GetMapping("/health")
    public Map<String, Object> health(HttpServletRequest request) {
        GatewayRegistry.Snapshot snapshot = registry.snapshot();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "UP");
        result.put("endpointCount", snapshot.endpoints().size());
        result.put("routeCount", snapshot.routes().size());
        result.put("uptimeSeconds", Duration.between(registry.startedAt(), Instant.now()).toSeconds());
        result.put("loadedAt", snapshot.loadedAt() == null ? "" : snapshot.loadedAt().toString());
        // 传输模块控制台开着时才给地址：管理台据此决定是否显示入口，避免点进去 404
        if (transferEnabled && transferConsoleEnabled) {
            String prefix = transferPrefix.startsWith("/") ? transferPrefix : "/" + transferPrefix;
            while (prefix.endsWith("/")) {
                prefix = prefix.substring(0, prefix.length() - 1);
            }
            result.put("transferConsoleUrl", request.getContextPath() + prefix + "/index.html");
        }
        return result;
    }

    @GetMapping("/requests")
    public Map<String, Object> requests(
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "q", required = false) String q) {
        int size = Math.min(Math.max(1, limit), 200);
        List<Map<String, Object>> items = new ArrayList<>();
        for (RequestRecorder.RequestRecord record : requestRecorder.list(size, q)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", record.id());
            item.put("at", record.at().toString());
            item.put("method", record.method());
            item.put("path", record.path());
            item.put("query", record.query());
            item.put("endpointId", record.endpointId());
            item.put("status", record.status());
            item.put("durationMs", record.durationMs());
            item.put("responsePreview", preview(record.responseBody()));
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", requestRecorder.size());
        result.put("items", items);
        return result;
    }

    @GetMapping("/recording")
    public Map<String, Object> recording() {
        GatewayProperties.Recording config = properties.getRecording();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", config.isEnabled());
        result.put("fullCapture", config.isFullCapture());
        result.put("persistEnabled", config.isPersistEnabled());
        result.put("persistDir", requestArchive.directory().toString());
        result.put("maxBodyChars", config.getMaxBodyChars());
        result.put("effectiveMaxBodyChars", config.effectiveMaxBodyChars());
        result.put("memoryEntries", requestRecorder.size());
        result.put("archivedCount", requestArchive.archivedCount());
        return result;
    }

    @GetMapping("/requests/{id}")
    public Map<String, Object> requestDetail(
            @PathVariable("id") long id) {
        RequestRecorder.RequestRecord record = requestRecorder.find(id);
        if (record == null) {
            throw new GatewayException(404, "REQUEST_NOT_FOUND", "录制记录不存在: " + id);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", record.id());
        result.put("at", record.at().toString());
        result.put("traceId", record.traceId());
        result.put("method", record.method());
        result.put("path", record.path());
        result.put("query", record.query());
        result.put("endpointId", record.endpointId());
        result.put("status", record.status());
        result.put("durationMs", record.durationMs());
        result.put("requestHeaders", record.requestHeaders());
        result.put("requestBody", record.requestBody());
        result.put("responseContentType", record.responseContentType());
        result.put("responseBody", record.responseBody());
        result.put("yaml", ReplayConfigGenerator.generate(record));
        return result;
    }

    @PostMapping("/requests/{id}/replay")
    public RequestReplayService.ReplayResult replayRequest(
            @PathVariable("id") long id,
            HttpServletRequest request) {
        String base = request.getScheme() + "://" + request.getServerName()
                + ":" + request.getServerPort() + request.getContextPath();
        return replayService.replay(id, base);
    }

    @DeleteMapping("/requests")
    public Map<String, Object> clearRequests() {
        requestRecorder.clear();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cleared", true);
        return result;
    }

    private String preview(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.length() <= 200 ? text : text.substring(0, 200) + "...";
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("stores", stateStore.sizes());
        return result;
    }

    @DeleteMapping("/state")
    public Map<String, Object> clearState() {
        stateStore.clearAll();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cleared", true);
        return result;
    }

    @DeleteMapping("/state/{name}")
    public Map<String, Object> clearStore(
            @PathVariable("name") String name) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cleared", stateStore.clear(name));
        result.put("store", name);
        return result;
    }

    @PostMapping("/endpoints/{id}/enabled")
    public Map<String, Object> toggleEndpoint(
            @PathVariable("id") String id,
            @RequestParam(name = "enabled", required = false) Boolean enabled) {
        EndpointDefinition endpoint = null;
        for (EndpointDefinition candidate : registry.snapshot().endpoints()) {
            if (id.equals(candidate.getId())) {
                endpoint = candidate;
                break;
            }
        }
        if (endpoint == null) {
            throw new GatewayException(404, "ENDPOINT_NOT_FOUND", "接口不存在: " + id);
        }
        boolean target = enabled != null
                ? enabled
                : !runtimeControls.isEnabled(id, endpoint.isEnabled());
        runtimeControls.setEnabled(id, target);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("enabled", target);
        result.put("runtimeOnly", true);
        return result;
    }

    @GetMapping("/fault")
    public Map<String, Object> fault() {
        return faultView(runtimeControls.fault());
    }

    @PostMapping("/fault")
    public Map<String, Object> updateFault(
            @RequestParam(name = "error-rate", required = false) Double errorRate,
            @RequestParam(name = "delay-ms", required = false) Long delayMs,
            @RequestParam(name = "status", required = false) Integer status,
            @RequestParam(name = "reset", required = false) Boolean reset) {
        if (Boolean.TRUE.equals(reset)) {
            runtimeControls.resetFault(properties);
            return faultView(runtimeControls.fault());
        }
        double rate = errorRate == null ? runtimeControls.fault().errorRate() : errorRate;
        long delay = delayMs == null ? runtimeControls.fault().delayMs() : delayMs;
        int code = status == null ? runtimeControls.fault().status() : status;
        if (rate < 0 || rate > 1) {
            throw new GatewayException(400, "INVALID_FAULT", "error-rate 必须在 0-1 之间");
        }
        if (delay < 0) {
            throw new GatewayException(400, "INVALID_FAULT", "delay-ms 不能为负数");
        }
        if (code < 400 || code > 599) {
            throw new GatewayException(400, "INVALID_FAULT", "status 必须是 4xx/5xx");
        }
        runtimeControls.updateFault(rate, delay, code);
        return faultView(runtimeControls.fault());
    }

    private Map<String, Object> faultView(RuntimeControls.FaultSettings settings) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("errorRate", settings.errorRate());
        result.put("delayMs", settings.delayMs());
        result.put("status", settings.status());
        result.put("code", settings.code());
        result.put("message", settings.message());
        return result;
    }

    private Map<String, Object> describe(EndpointDefinition endpoint, String sourceFile) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", endpoint.getId());
        item.put("path", endpoint.getPath());
        item.put("methods", endpoint.getMethods().isEmpty() ? List.of("*") : endpoint.getMethods());
        item.put("enabled", endpoint.isEnabled());
        item.put("runtimeEnabled", runtimeControls.isEnabled(endpoint.getId(), endpoint.isEnabled()));
        item.put("sourceFile", sourceFile == null ? "" : sourceFile);
        if (endpoint.getDescription() != null) {
            item.put("description", endpoint.getDescription());
        }
        if (!endpoint.getTags().isEmpty()) {
            item.put("tags", endpoint.getTags());
        }
        item.put("responseType", endpoint.getResponse().effectiveType());
        item.put("delayMs", endpoint.getDelayMs());
        if (endpoint.getDatasource() != null && !endpoint.getDatasource().isBlank()) {
            item.put("datasource", endpoint.getDatasource());
        }

        List<Map<String, Object>> params = new ArrayList<>();
        for (ParamDefinition param : endpoint.getRequest().getParams()) {
            Map<String, Object> paramMap = new LinkedHashMap<>();
            paramMap.put("name", param.getName());
            paramMap.put("in", param.getIn());
            paramMap.put("type", param.getType());
            paramMap.put("required", param.isRequired());
            params.add(paramMap);
        }
        item.put("params", params);

        List<String> scenarios = new ArrayList<>();
        for (ScenarioDefinition scenario : endpoint.getScenarios()) {
            scenarios.add(scenario.getName());
        }
        item.put("scenarios", scenarios);
        return item;
    }
}

