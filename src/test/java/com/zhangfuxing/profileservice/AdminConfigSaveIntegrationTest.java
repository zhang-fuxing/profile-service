package com.zhangfuxing.profileservice;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 可写配置文件保存测试：使用临时目录，覆盖写回、热加载和校验失败不落盘。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "gateway.admin-token=test-admin-token")
@ActiveProfiles("test")
class AdminConfigSaveIntegrationTest {

    private static final Path DIR = createDir();

    private static final Path CONFIG = DIR.resolve("editable.yml");

    private static final Path HISTORY_CONFIG = DIR.resolve("history.yml");

    private static final String ORIGINAL = """
            endpoints:
              - id: editable-original
                path: /editable/original
                methods: [GET]
                response:
                  status: 200
                  type: json
                  json:
                    ok: true
                    name: original
            """;

    private static final String HISTORY_V1 = """
            endpoints:
              - id: history-original
                path: /history/original
                methods: [GET]
                response:
                  type: json
                  json:
                    version: 1
            """;

    private static final String HISTORY_V2 = """
            endpoints:
              - id: history-changed
                path: /history/changed
                methods: [GET]
                response:
                  type: json
                  json:
                    version: 2
            """;

    private static final String CHANGED = """
            endpoints:
              - id: editable-changed
                path: /editable/changed
                methods: [GET]
                response:
                  status: 200
                  type: json
                  json:
                    ok: true
                    name: changed
            """;

    @Value("${local.server.port}")
    private int port;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Files.writeString(CONFIG, ORIGINAL, StandardCharsets.UTF_8);
        Files.writeString(HISTORY_CONFIG, HISTORY_V1, StandardCharsets.UTF_8);
        registry.add("gateway.endpoint-files[0]",
                () -> "file:" + DIR.toString().replace('\\', '/') + "/*.yml");
    }

    @Test
    void savesWritableFileAndHotReloads() throws Exception {
        JsonNode file = objectMapper.readTree(exchange("GET", "/__gateway/config-files/editable.yml",
                Map.of("X-Admin-Token", "test-admin-token"), null).body());
        assertTrue(file.get("writable").asBoolean());

        HttpResponse<String> save = exchange("PUT", "/__gateway/config-files/editable.yml",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"),
                CHANGED);
        assertEquals(200, save.statusCode(), save.body());
        JsonNode saved = objectMapper.readTree(save.body());
        assertTrue(saved.get("saved").asBoolean());
        assertEquals(2, saved.get("endpointCount").asInt());

        assertEquals(200, exchange("GET", "/editable/changed", Map.of(), null).statusCode());
        assertEquals(404, exchange("GET", "/editable/original", Map.of(), null).statusCode());
        assertEquals(CHANGED, Files.readString(CONFIG, StandardCharsets.UTF_8));
    }

    @Test
    void invalidContentIsRejectedWithoutWriting() throws Exception {
        String before = Files.readString(CONFIG, StandardCharsets.UTF_8);
        HttpResponse<String> save = exchange("PUT", "/__gateway/config-files/editable.yml",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"),
                "endpoints:\n  - id: broken\n    path: broken\n    methods: [GET]\n    response:\n      type: text\n");
        assertEquals(400, save.statusCode());
        assertEquals("CONFIG_FILE_INVALID", objectMapper.readTree(save.body()).get("code").asText());
        assertEquals(before, Files.readString(CONFIG, StandardCharsets.UTF_8));
    }

    /** 校验接口要给出可直接定位的行号与中文提示，供管理台跳转。 */
    @Test
    void validateReportsLineNumberForIndentationError() throws Exception {
        String broken = "endpoints:\n"
                + "  - id: broken-indent\n"
                + "    path: /broken\n"
                + "   response:\n"
                + "      type: json\n";
        HttpResponse<String> response = exchange("POST", "/__gateway/config-files/editable.yml/validate",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"), broken);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode result = objectMapper.readTree(response.body());
        assertFalse(result.get("valid").asBoolean(), response.body());

        JsonNode issues = result.get("issues");
        assertTrue(issues != null && issues.size() >= 1, "应返回定位信息: " + response.body());
        JsonNode issue = issues.get(0);
        assertTrue(issue.get("line").asInt() >= 1, response.body());
        assertTrue(issue.get("hint").asText().matches("(?s).*[\\u4e00-\\u9fa5].*"), response.body());
        assertTrue(result.get("errors").get(0).asText().startsWith("第 "), response.body());
    }

    /** enabled: false 的端点不注册路由，因此不应与启用端点争用同一 path + 方法。 */
    @Test
    void disabledEndpointDoesNotConflictButIsStillValidated() throws Exception {
        String bothEnabled = """
                endpoints:
                  - id: conflict-a
                    path: /conflict/demo
                    methods: [GET]
                    response:
                      type: json
                      json:
                        version: a
                  - id: conflict-b
                    path: /conflict/demo
                    methods: [GET]
                    response:
                      type: json
                      json:
                        version: b
                """;
        JsonNode invalid = validateContent(bothEnabled);
        assertFalse(invalid.get("valid").asBoolean(), invalid.toString());
        assertTrue(invalid.toString().contains("冲突"), invalid.toString());

        String oneDisabled = """
                endpoints:
                  - id: conflict-a
                    path: /conflict/demo
                    methods: [GET]
                    response:
                      type: json
                      json:
                        version: a
                  - id: conflict-b
                    path: /conflict/demo
                    methods: [GET]
                    enabled: false
                    response:
                      type: json
                      json:
                        version: b
                """;
        JsonNode valid = validateContent(oneDisabled);
        assertTrue(valid.get("valid").asBoolean(), valid.toString());
        assertEquals(2, valid.get("endpointCount").asInt());

        // 免于冲突判定不等于免于字段校验：停用的端点写错 path 仍然要报
        String disabledButBroken = """
                endpoints:
                  - id: broken-off
                    path: conflict/demo
                    methods: [GET]
                    enabled: false
                    response:
                      type: json
                      json:
                        ok: true
                """;
        JsonNode broken = validateContent(disabledButBroken);
        assertFalse(broken.get("valid").asBoolean(), broken.toString());
        assertTrue(broken.toString().contains("path 必须以 / 开头"), broken.toString());
    }

    private JsonNode validateContent(String content) throws Exception {
        HttpResponse<String> response = exchange("POST", "/__gateway/config-files/editable.yml/validate",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"), content);
        assertEquals(200, response.statusCode(), response.body());
        return objectMapper.readTree(response.body());
    }

    @Test
    void listsHistoryAndRollsBackPreviousVersion() throws Exception {
        HttpResponse<String> save = exchange("PUT", "/__gateway/config-files/history.yml",
                Map.of("X-Admin-Token", "test-admin-token", "Content-Type", "text/plain;charset=UTF-8"),
                HISTORY_V2);
        assertEquals(200, save.statusCode(), save.body());

        JsonNode history = objectMapper.readTree(exchange("GET",
                "/__gateway/config-files/history.yml/history",
                Map.of("X-Admin-Token", "test-admin-token"), null).body());
        assertTrue(history.get("history").size() >= 1);
        String id = history.get("history").get(0).get("id").asText();

        JsonNode snapshot = objectMapper.readTree(exchange("GET",
                "/__gateway/config-files/history.yml/history/" + id,
                Map.of("X-Admin-Token", "test-admin-token"), null).body());
        assertTrue(snapshot.get("content").asText().contains("history-original"));

        HttpResponse<String> rollback = exchange("POST",
                "/__gateway/config-files/history.yml/history/" + id + "/rollback",
                Map.of("X-Admin-Token", "test-admin-token"), null);
        assertEquals(200, rollback.statusCode(), rollback.body());
        assertEquals(HISTORY_V1, Files.readString(HISTORY_CONFIG, StandardCharsets.UTF_8));
        assertEquals(200, exchange("GET", "/history/original", Map.of(), null).statusCode());
        assertEquals(404, exchange("GET", "/history/changed", Map.of(), null).statusCode());
    }

    private static Path createDir() {
        try {
            return Files.createTempDirectory("gateway-admin-config-");
        } catch (IOException ex) {
            throw new IllegalStateException("无法创建临时配置目录", ex);
        }
    }

    private HttpResponse<String> exchange(String method, String path,
                                          Map<String, String> headers, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10));
        Map<String, String> allHeaders = new LinkedHashMap<>(headers);
        if (body != null) {
            allHeaders.putIfAbsent("Content-Type", "text/plain;charset=UTF-8");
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
