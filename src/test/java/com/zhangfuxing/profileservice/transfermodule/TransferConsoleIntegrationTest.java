package com.zhangfuxing.profileservice.transfermodule;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 传输模块控制台（打进 jar 的静态站点）的开关与路径。
 *
 * <p>控制台与 API 共用 {@code /transfer} 前缀：{@code /transfer} 补斜杠跳到
 * {@code /transfer/index.html}，{@code /transfer/assets/**} 是构建产物，
 * {@code /transfer/api/**} 仍要求凭据。</p>
 *
 * <p>产物放在 {@code classpath:/console/} 而不是 {@code static/}，所以这里也顺带验证
 * 「除了映射出来的几个 URL，其他地方拿不到页面」。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "modules.transfer.enabled=true",
        "file.storage.console.enabled=true",
        "file.storage.auth.keys[0].name=internal",
        "file.storage.auth.keys[0].key=test-internal-key"
})
@ActiveProfiles("test")
class TransferConsoleIntegrationTest {

    /** 控制台只读静态资源，不写文件；仍需要一个合法的安全目录让模块启动 */
    private static final Path ROOT = Path.of("target/transfer-console-it").toAbsolutePath().normalize();

    /** 从 index.html 里抓出真正的产物文件名（带内容哈希，不能写死） */
    private static final Pattern ASSET = Pattern.compile("(?:\\./)?(assets/[A-Za-z0-9._-]+\\.js)");

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void transferProperties(DynamicPropertyRegistry registry) {
        deleteTree();
        registry.add("file.storage.temp-dir", () -> ROOT.resolve("tmp").toString());
        registry.add("file.storage.safe-roots[0].id", () -> "docs");
        registry.add("file.storage.safe-roots[0].name", () -> "文档库");
        registry.add("file.storage.safe-roots[0].path", () -> ROOT.resolve("docs").toString());
        registry.add("transfer.datasource.url", () -> "jdbc:h2:mem:transfer_console_it;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
        registry.add("transfer.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("transfer.jpa.dialect", () -> "org.hibernate.dialect.H2Dialect");
    }

    @Test
    void entryRedirectsToIndex() throws Exception {
        HttpResponse<String> response = send("/transfer");
        assertEquals(302, response.statusCode());
        assertEquals("/transfer/index.html", response.headers().firstValue("Location").orElseThrow());
    }

    @Test
    void indexAndAssetsAreServed() throws Exception {
        HttpResponse<String> page = send("/transfer/index.html");
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("id=\"app\""), "应返回控制台首页");

        Matcher matcher = ASSET.matcher(page.body());
        assertTrue(matcher.find(), "首页应引用构建产物 JS");
        HttpResponse<String> script = send("/transfer/" + matcher.group(1));
        assertEquals(200, script.statusCode());
        assertTrue(script.headers().firstValue("Content-Type").orElse("").contains("javascript"));
    }

    @Test
    void apiStillRequiresKey() throws Exception {
        assertEquals(401, send("/transfer/api/v1/storage/roots").statusCode());
    }

    @Test
    void healthAdvertisesConsoleUrl() throws Exception {
        HttpResponse<String> health = send("/__gateway/health");
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("transferConsoleUrl"), "开启控制台后健康检查应给出入口地址");
    }

    /** 产物不在静态资源默认目录，直接按文件名访问应该查不到 */
    @Test
    void rawStaticPathIsNotExposed() throws Exception {
        assertEquals(404, send("/console/index.html").statusCode());
    }

    private HttpResponse<String> send(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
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
                    // 清理失败不影响测试结论
                }
            });
        } catch (IOException ignored) {
            // 目录遍历失败同样不阻断测试
        }
    }
}
