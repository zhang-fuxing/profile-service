package com.zhangfuxing.profileservice;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 单页应用版管理台：入口页、旧地址跳转与静态资源映射。
 *
 * <p>默认 {@code gateway.admin-ui=spa}，页面由 {@code admin-ui/} 构建产物提供，
 * 服务端只发 index.html 并把旧的三页地址跳到 hash 路由。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "gateway.admin-token=test-admin-token")
@ActiveProfiles("test")
class AdminSpaIntegrationTest {

    private static final Pattern ASSET = Pattern.compile("(?:\\./|/assets/)(assets/[^\"']+)");

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Test
    void entryRedirectsToTrailingSlashAndServesIndex() throws Exception {
        HttpResponse<String> entry = get("/__gateway/ui", Map.of());
        assertEquals(302, entry.statusCode(), "无尾斜杠的入口必须跳转，否则相对资源会解析到上一级");
        assertEquals("/__gateway/ui/", entry.headers().firstValue("Location").orElse(""));

        HttpResponse<String> index = get("/__gateway/ui/", Map.of());
        assertEquals(200, index.statusCode());
        assertTrue(index.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        assertTrue(index.body().contains("id=\"app\""), "应返回单页应用外壳");
        assertFalse(index.body().contains("admin-endpoints.js"), "不应再引用旧页面脚本");
        assertTrue(index.headers().firstValue("Cache-Control").orElse("").contains("no-cache"),
                "入口页不能缓存，避免升级后仍加载旧 hash 资源");
        assertTrue(index.body().contains("__GATEWAY_ADMIN__"),
                "入口页应注入接口前缀，admin-path 改名或挂在 context-path 下时前端才拼得对");
        assertTrue(index.body().contains("/__gateway"), "默认前缀应写进注入脚本");
    }

    @Test
    void builtAssetsAreServedUnderAdminUiPrefix() throws Exception {
        HttpResponse<String> index = get("/__gateway/ui/", Map.of());
        Matcher matcher = ASSET.matcher(index.body());
        assertTrue(matcher.find(), "index.html 应引用构建出的 assets，实际内容：" + index.body());

        HttpResponse<String> script = get("/__gateway/ui/" + matcher.group(1), Map.of());
        assertEquals(200, script.statusCode());
        assertTrue(script.headers().firstValue("Content-Type").orElse("").contains("javascript"));
        assertFalse(script.body().isEmpty());
    }

    @Test
    void legacyPageUrlsRedirectToHashRoutes() throws Exception {
        assertRedirect("/__gateway/ui/endpoints", "/__gateway/ui/#/endpoints");
        assertRedirect("/__gateway/ui/requests", "/__gateway/ui/#/requests");
        assertRedirect("/__gateway/ui/config", "/__gateway/ui/#/config");
    }

    @Test
    void adminRootServesSpaWithoutToken() throws Exception {
        // /ui/** 在认证过滤器里整体放行，令牌由前端在调用接口时带，因此入口页本身不需要令牌
        HttpResponse<String> index = get("/__gateway/ui/", Map.of());
        assertEquals(200, index.statusCode());
        assertTrue(index.body().contains("id=\"app\""));
    }

    private void assertRedirect(String from, String expectedLocation) throws Exception {
        HttpResponse<String> response = get(from, Map.of());
        assertEquals(302, response.statusCode(), from + " 应跳转到 hash 路由");
        assertEquals(expectedLocation, response.headers().firstValue("Location").orElse(""));
    }

    private HttpResponse<String> get(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        headers.forEach(builder::header);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
