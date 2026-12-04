package com.zhangfuxing.profileservice.transfer;

import org.junit.jupiter.api.AfterAll;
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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 传输模块开启后的端到端测试。
 *
 * <p>验证三件事：</p>
 * <ol>
 *   <li>模块挂在 {@code /transfer} 下，鉴权生效，且没有泄露到根路径；</li>
 *   <li>同一个进程里的网关仍正常（前缀隔离没有误伤主应用）；</li>
 *   <li>分片上传 → 完成 → 全量下载 / Range 下载整条链路可用。</li>
 * </ol>
 *
 * <p>用真实 Tomcat + JDK HttpClient，不依赖 MockMvc：前缀是 Servlet 层的映射，
 * MockMvc 不经过容器，测不出真实行为。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "modules.transfer.enabled=true",
        "file.storage.console.enabled=false",
        "file.storage.auth.keys[0].name=internal",
        "file.storage.auth.keys[0].key=test-internal-key",
        "file.storage.auth.keys[0].admin=true"
})
@ActiveProfiles("test")
class TransferModuleIntegrationTest {

    /** 测试数据放在系统临时目录，避免污染源码树；进程退出后由 @AfterAll 清理 */
    private static final Path ROOT = Path.of(System.getProperty("java.io.tmpdir"),
            "profile-transfer-it-" + UUID.randomUUID());

    private static final String API_KEY = "test-internal-key";

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Value("${local.server.port}")
    private int port;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void transferProperties(DynamicPropertyRegistry registry) {
        registry.add("file.storage.temp-dir", () -> ROOT.resolve("tmp").toString());
        registry.add("file.storage.safe-roots[0].id", () -> "docs");
        registry.add("file.storage.safe-roots[0].name", () -> "文档库");
        registry.add("file.storage.safe-roots[0].path", () -> ROOT.resolve("docs").toString());
        registry.add("file.storage.safe-roots[1].id", () -> "share");
        registry.add("file.storage.safe-roots[1].name", () -> "共享盘");
        registry.add("file.storage.safe-roots[1].path", () -> ROOT.resolve("share").toString());
        registry.add("transfer.datasource.url", () -> "jdbc:sqlite:" + ROOT.resolve("meta.db"));
    }

    @AfterAll
    static void cleanup() throws IOException {
        if (!Files.exists(ROOT)) {
            return;
        }
        try (var walk = Files.walk(ROOT)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不影响测试结论
                }
            });
        }
    }

    @Test
    void transferApiRequiresApiKey() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/transfer/api/v1/storage/roots")).GET());

        assertEquals(401, response.statusCode());
        assertTrue(response.body().contains("40100"), "未带凭据时应返回传输模块自己的错误码");
    }

    @Test
    void transferApiReturnsConfiguredRoots() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/transfer/api/v1/storage/roots"))
                .header("X-API-Key", API_KEY).GET());

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals(2, body.path("data").size());
        assertEquals("docs", body.path("data").get(0).path("id").asString());
    }

    @Test
    void gatewayStillWorksAfterTransferEnabled() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/__gateway/health")).GET());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"status\":\"UP\""));
    }

    @Test
    void transferPathIsNotExposedAtRoot() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/v1/storage/roots"))
                .header("X-API-Key", API_KEY).GET());

        assertEquals(404, response.statusCode(), "不带 /transfer 前缀时不应命中传输模块");
    }

    @Test
    void chunkedUploadAndRangeDownload() throws Exception {
        String content = "hello";
        String initUrl = "/transfer/api/v1/upload/init?rootId=share&relPath="
                + URLEncoder.encode("it/hello.txt", StandardCharsets.UTF_8) + "&totalSize=" + content.length();

        HttpResponse<String> init = send(HttpRequest.newBuilder(uri(initUrl))
                .header("X-API-Key", API_KEY).POST(HttpRequest.BodyPublishers.noBody()));
        assertEquals(200, init.statusCode(), init.body());
        String uploadId = objectMapper.readTree(init.body()).path("data").path("uploadId").asString();

        HttpResponse<String> chunk = send(HttpRequest.newBuilder(uri("/transfer/api/v1/upload/" + uploadId + "/chunk/0"))
                .header("X-API-Key", API_KEY)
                .header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofString(content)));
        assertEquals(200, chunk.statusCode(), chunk.body());

        HttpResponse<String> complete = send(HttpRequest.newBuilder(uri("/transfer/api/v1/upload/" + uploadId + "/complete"))
                .header("X-API-Key", API_KEY).POST(HttpRequest.BodyPublishers.noBody()));
        assertEquals(200, complete.statusCode(), complete.body());
        String fileId = objectMapper.readTree(complete.body()).path("data").path("fileId").asString();

        HttpResponse<String> full = send(HttpRequest.newBuilder(uri("/transfer/api/v1/files/" + fileId + "/download"))
                .header("X-API-Key", API_KEY).GET());
        assertEquals(200, full.statusCode());
        assertEquals(content, full.body());

        HttpResponse<String> range = send(HttpRequest.newBuilder(uri("/transfer/api/v1/files/" + fileId + "/download"))
                .header("X-API-Key", API_KEY)
                .header("Range", "bytes=1-3").GET());
        assertEquals(206, range.statusCode());
        assertEquals("ell", range.body());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return client.send(builder.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
