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
 * 管理台认证与配置接口测试：使用独立上下文配置非空 admin-token。
 *
 * <p>页面本身是单页应用外壳，入口与静态资源断言见 {@link AdminSpaIntegrationTest}。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "gateway.admin-token=test-admin-token")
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
    void adminApiRequiresToken() throws Exception {
        HttpResponse<String> unauthorized = exchange("GET", "/__gateway/endpoints", Map.of(), null);
        assertEquals(401, unauthorized.statusCode());
        assertEquals("ADMIN_UNAUTHORIZED", objectMapper.readTree(unauthorized.body()).get("code").asText());

        HttpResponse<String> authorized = exchange("GET", "/__gateway/endpoints",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, authorized.statusCode());
    }

    @Test
    void unauthenticatedServesSpaShellButNotApi() throws Exception {
        // 入口页在过滤器白名单里，由前端自己弹令牌；数据接口仍然 401
        HttpResponse<String> shell = exchange("GET", "/__gateway/ui/", Map.of(), null);
        assertEquals(200, shell.statusCode());
        assertTrue(shell.body().contains("id=\"app\""));
        assertFalse(shell.body().contains("GW_ADMIN_SESSION"), "入口页不应下发会话");

        HttpResponse<String> api = exchange("GET", "/__gateway/requests", Map.of(), null);
        assertEquals(401, api.statusCode());
    }

    @Test
    void cookieLoginGrantsConsoleAndApiAccess() throws Exception {
        HttpResponse<String> login = exchange("POST", "/__gateway/session",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, login.statusCode());
        String setCookie = login.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(setCookie.contains("GW_ADMIN_SESSION="));

        String cookie = setCookie.split(";", 2)[0];
        HttpResponse<String> page = exchange("GET", "/__gateway/ui/", Map.of("Cookie", cookie), null);
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("id=\"app\""));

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
