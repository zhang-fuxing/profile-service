package com.zhangfuxing.profileservice.transfermodule;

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
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        "file.storage.auth.keys[0].admin=true",
        "gateway.endpoint-files[0]=classpath:gateway/transfer-endpoints.yml"
})
@ActiveProfiles("test")
class TransferModuleIntegrationTest {

    /** 测试数据放在 target 下：目录端点的 path 与安全目录必须指向同一个真实路径 */
    private static final Path ROOT = Path.of("target/transfer-it").toAbsolutePath().normalize();

    private static final String API_KEY = "test-internal-key";

    /** 每次类加载一个独立的库名，避免同 JVM 内复用到上一次的建表结果 */
    private static final String DB_ID = UUID.randomUUID().toString().replace("-", "");

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Value("${local.server.port}")
    private int port;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void transferProperties(DynamicPropertyRegistry registry) {
        // 必须在上下文启动前清理：SQLite 库文件若带着上次的 -journal/-wal 残留，
        // 会被当成「有未完成事务」，首次写入直接 SQLITE_BUSY。
        deleteTree();
        registry.add("file.storage.temp-dir", () -> ROOT.resolve("tmp").toString());
        registry.add("file.storage.safe-roots[0].id", () -> "docs");
        registry.add("file.storage.safe-roots[0].name", () -> "文档库");
        registry.add("file.storage.safe-roots[0].path", () -> ROOT.resolve("docs").toString());
        registry.add("file.storage.safe-roots[1].id", () -> "share");
        registry.add("file.storage.safe-roots[1].name", () -> "共享盘");
        registry.add("file.storage.safe-roots[1].path", () -> ROOT.resolve("share").toString());
        // 测试库用 H2 内存库：SQLite 是单写者文件库，测试 JVM 内的多连接/残留 -journal
        // 会让首次写入偶发 SQLITE_BUSY；库实现由 TransferPathsTest 与手工联调覆盖。
        registry.add("transfer.datasource.url", () -> "jdbc:h2:mem:transfer_it_" + DB_ID
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
        registry.add("transfer.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("transfer.jpa.dialect", () -> "org.hibernate.dialect.H2Dialect");
    }

    private static void deleteTree() {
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
        } catch (IOException ignored) {
            // 目录遍历失败同样不阻断测试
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
        // 每次用唯一路径：上下文启动时已建好目录，测试之间不能靠「先删目录」隔离
        String relPath = "it-" + UUID.randomUUID() + "/hello.txt";
        String initUrl = "/transfer/api/v1/upload/init?rootId=share&relPath="
                + URLEncoder.encode(relPath, StandardCharsets.UTF_8) + "&totalSize=" + content.length();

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

    @Test
    void directoryEndpointUsesTransferDownloadLink() throws Exception {
        String content = "directory-bridge";
        String fileName = "from-" + UUID.randomUUID() + ".txt";
        String initUrl = "/transfer/api/v1/upload/init?rootId=docs&relPath="
                + URLEncoder.encode(fileName, StandardCharsets.UTF_8) + "&totalSize=" + content.length();
        HttpResponse<String> init = send(HttpRequest.newBuilder(uri(initUrl))
                .header("X-API-Key", API_KEY).POST(HttpRequest.BodyPublishers.noBody()));
        assertEquals(200, init.statusCode(), init.body());
        String uploadId = objectMapper.readTree(init.body()).path("data").path("uploadId").asString();

        send(HttpRequest.newBuilder(uri("/transfer/api/v1/upload/" + uploadId + "/chunk/0"))
                .header("X-API-Key", API_KEY)
                .header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofString(content)));

        HttpResponse<String> complete = send(HttpRequest.newBuilder(uri("/transfer/api/v1/upload/" + uploadId + "/complete"))
                .header("X-API-Key", API_KEY).POST(HttpRequest.BodyPublishers.noBody()));
        assertEquals(200, complete.statusCode(), complete.body());

        // 目录页应把该文件渲染成 transfer 的签名直链
        HttpResponse<String> page = send(HttpRequest.newBuilder(uri("/transfer-docs/")).GET());
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains(fileName), "目录页应包含刚上传的文件");
        assertTrue(page.body().contains("/transfer/api/v1/files/"), "目录页应包含传输模块的下载直链");

        // 直接访问文件地址应 302 到 transfer，而不是由网关自己搬字节
        HttpResponse<String> redirect = send(HttpRequest.newBuilder(uri("/transfer-docs/" + fileName + "?download=true")).GET());
        assertEquals(302, redirect.statusCode());
        String location = redirect.headers().firstValue("Location").orElseThrow();
        assertTrue(location.contains("/transfer/api/v1/files/"), location);

        URI target = location.startsWith("http") ? URI.create(location) : uri(location);
        HttpResponse<String> download = send(HttpRequest.newBuilder(target).GET());
        assertEquals(200, download.statusCode());
        assertEquals(content, download.body());
    }

    /**
     * 目录页的分片上传：浏览器不需要 transfer 的 API Key，走网关的 chunk-* 动作，
     * 权限由目录会话/公开策略控制，落盘复用传输模块的分片存储。
     */
    @Test
    void directoryChunkUploadThroughGateway() throws Exception {
        String content = "chunked-through-gateway";
        String fileName = "chunk-" + UUID.randomUUID() + ".txt";

        String initUrl = "/__gateway/directory-chunks/init?endpoint=transfer-docs&dir=&filename="
                + URLEncoder.encode(fileName, StandardCharsets.UTF_8) + "&size=" + content.length();
        HttpResponse<String> init = send(HttpRequest.newBuilder(uri(initUrl))
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertEquals(200, init.statusCode(), init.body());
        JsonNode session = objectMapper.readTree(init.body());
        String uploadId = session.path("uploadId").asString();
        assertFalse(uploadId.isBlank(), "init 应返回 uploadId");
        assertTrue(session.path("chunkCount").asInt() >= 1);

        HttpResponse<String> chunk = send(HttpRequest.newBuilder(uri(
                        "/__gateway/directory-chunks/chunk?endpoint=transfer-docs&uploadId="
                                + uploadId + "&index=0"))
                .POST(HttpRequest.BodyPublishers.ofString(content)));
        assertEquals(200, chunk.statusCode(), chunk.body());

        HttpResponse<String> complete = send(HttpRequest.newBuilder(uri(
                        "/__gateway/directory-chunks/complete?endpoint=transfer-docs&uploadId=" + uploadId))
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertEquals(200, complete.statusCode(), complete.body());
        String fileId = objectMapper.readTree(complete.body()).path("fileId").asString();
        assertFalse(fileId.isBlank(), "complete 应返回 fileId");

        HttpResponse<String> page = send(HttpRequest.newBuilder(uri("/transfer-docs/")).GET());
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains(fileName), "分片上传完成后目录页应出现该文件");
        assertTrue(page.body().contains("/transfer/api/v1/files/"));

        HttpResponse<String> redirect = send(HttpRequest.newBuilder(
                uri("/transfer-docs/" + fileName + "?download=true")).GET());
        assertEquals(302, redirect.statusCode());
        String location = redirect.headers().firstValue("Location").orElseThrow();
        URI target = location.startsWith("http") ? URI.create(location) : uri(location);
        HttpResponse<String> download = send(HttpRequest.newBuilder(target).GET());
        assertEquals(200, download.statusCode());
        assertEquals(content, download.body());
    }

    /** 控制台默认关闭：产物虽然在 jar 里，但页面与静态资源都必须是 404 */
    @Test
    void consolePageIsClosedByDefault() throws Exception {
        HttpResponse<String> page = send(HttpRequest.newBuilder(uri("/transfer/index.html")).GET());
        assertEquals(404, page.statusCode());
        assertTrue(page.body().contains("40410"), "关闭时应返回控制台自己的错误码");
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return client.send(builder.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
