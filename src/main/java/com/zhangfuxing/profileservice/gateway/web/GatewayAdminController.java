package com.zhangfuxing.profileservice.gateway.web;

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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

    private static final String ADMIN_TOKEN_HEADER = "X-Admin-Token";

    private static final String CONSOLE_RESOURCE = "gateway/admin-console.html";

    private final GatewayRegistry registry;

    private final GatewayProperties properties;

    private final OpenApiBuilder openApiBuilder;

    private final RuntimeControls runtimeControls;

    private final RequestRecorder requestRecorder;

    private final RequestArchive requestArchive;

    private final StateStore stateStore;

    private final String consoleHtml;

    public GatewayAdminController(GatewayRegistry registry,
                                  GatewayProperties properties,
                                  OpenApiBuilder openApiBuilder,
                                  RuntimeControls runtimeControls,
                                  RequestRecorder requestRecorder,
                                  RequestArchive requestArchive,
                                  StateStore stateStore) {
        this.registry = registry;
        this.properties = properties;
        this.openApiBuilder = openApiBuilder;
        this.runtimeControls = runtimeControls;
        this.requestRecorder = requestRecorder;
        this.requestArchive = requestArchive;
        this.stateStore = stateStore;
        this.consoleHtml = readConsole();
    }

    /**
     * 管理控制台页面。页面本身不含业务数据，接口清单等仍由 {@code /endpoints} 读取并校验令牌。
     * 同时挂在管理前缀根路径上，直接访问 {@code /__gateway} 即可打开。
     */
    @GetMapping(value = {"", "/", "/ui"}, produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> console() {
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(consoleHtml);
    }

    @GetMapping("/endpoints")
    public Map<String, Object> endpoints(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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

    @PostMapping("/reload")
    public ResponseEntity<Map<String, Object>> reload(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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
    public Map<String, Object> openapi(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
        return openApiBuilder.build(registry.snapshot());
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        GatewayRegistry.Snapshot snapshot = registry.snapshot();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "UP");
        result.put("endpointCount", snapshot.endpoints().size());
        result.put("routeCount", snapshot.routes().size());
        result.put("uptimeSeconds", Duration.between(registry.startedAt(), Instant.now()).toSeconds());
        result.put("loadedAt", snapshot.loadedAt() == null ? "" : snapshot.loadedAt().toString());
        return result;
    }

    private String readConsole() {
        try (InputStream in = new ClassPathResource(CONSOLE_RESOURCE).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("管理控制台页面缺失: " + CONSOLE_RESOURCE, ex);
        }
    }

    @GetMapping("/requests")
    public Map<String, Object> requests(
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "q", required = false) String q,
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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
    public Map<String, Object> recording(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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
            @PathVariable("id") long id,
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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

    @DeleteMapping("/requests")
    public Map<String, Object> clearRequests(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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
    public Map<String, Object> state(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("stores", stateStore.sizes());
        return result;
    }

    @DeleteMapping("/state")
    public Map<String, Object> clearState(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
        stateStore.clearAll();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cleared", true);
        return result;
    }

    @DeleteMapping("/state/{name}")
    public Map<String, Object> clearStore(
            @PathVariable("name") String name,
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cleared", stateStore.clear(name));
        result.put("store", name);
        return result;
    }

    @PostMapping("/endpoints/{id}/enabled")
    public Map<String, Object> toggleEndpoint(
            @PathVariable("id") String id,
            @RequestParam(name = "enabled", required = false) Boolean enabled,
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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
    public Map<String, Object> fault(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
        return faultView(runtimeControls.fault());
    }

    @PostMapping("/fault")
    public Map<String, Object> updateFault(
            @RequestParam(name = "error-rate", required = false) Double errorRate,
            @RequestParam(name = "delay-ms", required = false) Long delayMs,
            @RequestParam(name = "status", required = false) Integer status,
            @RequestParam(name = "reset", required = false) Boolean reset,
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        requireAdmin(adminToken);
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

    private void requireAdmin(String adminToken) {
        String expected = properties.getAdminToken();
        if (expected == null || expected.isBlank()) {
            return;
        }
        String actual = adminToken == null ? "" : adminToken;
        boolean matched = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            throw new GatewayException(401, "ADMIN_UNAUTHORIZED", "管理令牌缺失或不正确");
        }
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

