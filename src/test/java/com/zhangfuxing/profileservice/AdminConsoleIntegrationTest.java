package com.zhangfuxing.profileservice;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理台认证与配置文件读写接口测试：使用独立上下文配置非空 admin-token。
 *
 * <p>页面断言针对内置 Thymeleaf 实现，因此显式关闭单页应用；SPA 入口见
 * {@link AdminSpaIntegrationTest}。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"gateway.admin-token=test-admin-token", "gateway.admin-ui=legacy"})
@ActiveProfiles("test")
class AdminConsoleIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Test
    void splitPagesAndStaticAssetsAreServed() throws Exception {
        HttpResponse<String> endpoints = exchange("GET", "/__gateway/ui",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, endpoints.statusCode());
        assertTrue(endpoints.body().contains("/__gateway/ui/requests"));
        assertTrue(endpoints.body().contains("/__gateway/ui/config"));
        assertTrue(endpoints.body().contains("admin-endpoints.js"));

        HttpResponse<String> requests = exchange("GET", "/__gateway/ui/requests",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, requests.statusCode());
        assertTrue(requests.body().contains("req-search"));
        assertTrue(requests.body().contains("请求记录"));

        HttpResponse<String> config = exchange("GET", "/__gateway/ui/config",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, config.statusCode());
        assertTrue(config.body().contains("config-editor"));
        assertTrue(config.body().contains("端点配置文件"));

        HttpResponse<String> css = exchange("GET", "/gateway/admin.css", Map.of(), null);
        assertEquals(200, css.statusCode());
        assertTrue(css.headers().firstValue("Content-Type").orElse("").startsWith("text/css"));

        HttpResponse<String> script = exchange("GET", "/gateway/admin-common.js", Map.of(), null);
        assertEquals(200, script.statusCode());
        assertTrue(script.headers().firstValue("Content-Type").orElse("").contains("javascript"));

        HttpResponse<String> login = exchange("GET", "/__gateway/ui/requests", Map.of(), null);
        assertEquals(200, login.statusCode());
        assertTrue(login.body().contains("管理令牌"));
        assertFalse(login.body().contains("req-search"));
    }

    @Test
    void copyHelperFallsBackWhenClipboardApiIsUnavailable() throws Exception {
        HttpClient client = HttpClient.newHttpClient();

        // navigator.clipboard 只在安全上下文存在，内网 http 部署时必须走 execCommand 兜底
        HttpResponse<String> common = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/gateway/admin-common.js"))
                .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, common.statusCode());
        assertTrue(common.body().contains("isSecureContext"), "复制应判断是否安全上下文");
        assertTrue(common.body().contains("execCommand('copy')"), "复制应保留 execCommand 兜底");
        assertTrue(common.body().contains("copy: copyText"), "复制工具应通过 GatewayUI.copy 暴露");

        for (String asset : new String[]{"admin-endpoints.js", "admin-requests.js"}) {
            HttpResponse<String> script = client.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/gateway/" + asset))
                    .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, script.statusCode());
            assertTrue(script.body().contains("ui.copy("), asset + " 应使用统一复制工具");
            assertFalse(script.body().contains("navigator.clipboard.writeText"),
                    asset + " 不应直接调用 navigator.clipboard");
        }
    }

    @Test
    void adminApiRequiresToken() throws Exception {
        HttpResponse<String> unauthorized = exchange("GET", "/__gateway/endpoints", Map.of(), null);
        assertEquals(401, unauthorized.statusCode());
        assertEquals("ADMIN_UNAUTHORIZED", objectMapper.readTree(unauthorized.body()).get("code").asText());

        HttpResponse<String> authorized = exchange("GET", "/__gateway/endpoints",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, authorized.statusCode());
    }

    @Test
    void unauthenticatedPageShowsLogin() throws Exception {
        HttpResponse<String> response = exchange("GET", "/__gateway/ui", Map.of(), null);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("管理令牌"));
        assertTrue(response.body().contains("type=\"password\""));
        assertFalse(response.body().contains("接口数"));
    }

    @Test
    void cookieLoginGrantsConsoleAndApiAccess() throws Exception {
        HttpResponse<String> login = exchange("POST", "/__gateway/session",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, login.statusCode());
        String setCookie = login.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(setCookie.contains("GW_ADMIN_SESSION="));

        String cookie = setCookie.split(";", 2)[0];
        HttpResponse<String> page = exchange("GET", "/__gateway/ui", Map.of("Cookie", cookie), null);
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("接口数"));

        HttpResponse<String> endpoints = exchange("GET", "/__gateway/endpoints",
                Map.of("Cookie", cookie), null);
        assertEquals(200, endpoints.statusCode());
    }

    @Test
    void logoutRevokesSession() throws Exception {
        HttpResponse<String> login = exchange("POST", "/__gateway/session",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        String cookie = login.headers().firstValue("Set-Cookie").orElse("").split(";", 2)[0];

        HttpResponse<String> logout = exchange("DELETE", "/__gateway/session",
                Map.of("Cookie", cookie), null);
        assertEquals(200, logout.statusCode());

        HttpResponse<String> endpoints = exchange("GET", "/__gateway/endpoints",
                Map.of("Cookie", cookie), null);
        assertEquals(401, endpoints.statusCode());
    }

    @Test
    void listsConfigFilesAndMarksClasspathReadonly() throws Exception {
        HttpResponse<String> response = exchange("GET", "/__gateway/config-files",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, response.statusCode());
        JsonNode files = objectMapper.readTree(response.body()).get("files");
        assertNotNull(files);
        assertTrue(files.size() >= 1);
        assertEquals("test-endpoints.yml", files.get(0).get("name").asText());
        assertFalse(files.get(0).get("writable").asBoolean());
    }

    @Test
    void validatesEditedContentAgainstRunningConfiguration() throws Exception {
        HttpResponse<String> file = exchange("GET", "/__gateway/config-files/test-endpoints.yml",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, file.statusCode());
        String content = objectMapper.readTree(file.body()).get("content").asText();

        HttpResponse<String> valid = exchange("POST",
                "/__gateway/config-files/test-endpoints.yml/validate",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"),
                content);
        assertEquals(200, valid.statusCode());
        JsonNode validBody = objectMapper.readTree(valid.body());
        assertTrue(validBody.get("valid").asBoolean());
        assertEquals(35, validBody.get("endpointCount").asInt());

        HttpResponse<String> invalid = exchange("POST",
                "/__gateway/config-files/test-endpoints.yml/validate",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"),
                "endpoints:\n  - id: broken\n    path: broken\n    methods: [GET]\n    response:\n      type: text\n");
        assertEquals(200, invalid.statusCode());
        JsonNode invalidBody = objectMapper.readTree(invalid.body());
        assertFalse(invalidBody.get("valid").asBoolean());
        assertTrue(invalidBody.get("errors").size() > 0);
    }

    @Test
    void previewsImportedOpenApiAsEndpointYaml() throws Exception {
        String openapi = """
                {"openapi":"3.0.0","paths":{"/imported/{id}":{"get":{
                  "operationId":"importedThing",
                  "parameters":[{"name":"id","in":"path","required":true,"schema":{"type":"string"}}],
                  "responses":{"200":{"content":{"application/json":{"example":{"ok":true}}}}}
                }}}}
                """;
        HttpResponse<String> response = exchange("POST",
                "/__gateway/import/preview?format=auto",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"),
                openapi);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode result = objectMapper.readTree(response.body());
        assertEquals("openapi", result.get("format").asText());
        assertEquals(1, result.get("endpointCount").asInt());
        assertTrue(result.get("yaml").asText().contains("path: /imported/{id}"));
    }

    @Test
    void saveRejectsReadonlyClasspathFile() throws Exception {
        HttpResponse<String> response = exchange("PUT",
                "/__gateway/config-files/test-endpoints.yml",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"),
                "endpoints: []\n");
        assertEquals(409, response.statusCode());
        assertEquals("CONFIG_FILE_READONLY", objectMapper.readTree(response.body()).get("code").asText());
    }

    private HttpResponse<String> exchange(String method, String path,
                                          Map<String, String> headers, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10));
        Map<String, String> allHeaders = new LinkedHashMap<>(headers);
        if (body != null && !allHeaders.containsKey("Content-Type")) {
            allHeaders.put("Content-Type", "text/plain;charset=UTF-8");
        }
        allHeaders.forEach(builder::header);
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
