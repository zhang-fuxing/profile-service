package com.example.profileservice.gateway.web;

import com.example.profileservice.gateway.config.GatewayProperties;
import com.example.profileservice.gateway.core.GatewayRegistry;
import com.example.profileservice.gateway.model.EndpointDefinition;
import com.example.profileservice.gateway.model.ParamDefinition;
import com.example.profileservice.gateway.model.ScenarioDefinition;
import com.example.profileservice.gateway.openapi.OpenApiBuilder;
import com.example.profileservice.gateway.support.GatewayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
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

    private final String consoleHtml;

    public GatewayAdminController(GatewayRegistry registry,
                                  GatewayProperties properties,
                                  OpenApiBuilder openApiBuilder) {
        this.registry = registry;
        this.properties = properties;
        this.openApiBuilder = openApiBuilder;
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
            items.add(describe(endpoint));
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

    private Map<String, Object> describe(EndpointDefinition endpoint) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", endpoint.getId());
        item.put("path", endpoint.getPath());
        item.put("methods", endpoint.getMethods().isEmpty() ? List.of("*") : endpoint.getMethods());
        item.put("enabled", endpoint.isEnabled());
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
