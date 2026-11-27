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
        assertEquals(1, saved.get("endpointCount").asInt());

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
