package com.zhangfuxing.profileservice.transfermodule;

import com.zhangfuxing.profileservice.filetransfer.web.AuthFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 传输模块关闭时的启动形态。
 *
 * <p>这是「内嵌模块」的核心不变量：{@code modules.transfer.enabled=false} 时，
 * 引擎的类一个都不该进容器，路由不该存在，网关必须和融合前完全一样。</p>
 *
 * <p>为什么单独一个测试类：包名统一后引擎落在主扫描根下，一旦主扫描把它吃进去，
 * 关闭态会带着整个传输栈启动（缺 {@code ObjectMapper} 就直接起不来）。这条用例把
 * 「引擎 bean 数量为 0」钉死，比只看 HTTP 状态码更早暴露问题。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "modules.transfer.enabled=false"
})
@ActiveProfiles("test")
class TransferModuleDisabledIntegrationTest {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Autowired
    private ApplicationContext context;

    @Value("${local.server.port}")
    private int port;

    /** 引擎组件（含认证过滤器）不得进入容器 */
    @Test
    void engineBeansAreNotRegistered() {
        assertEquals(0, context.getBeanNamesForType(AuthFilter.class).length,
                "关闭传输模块时不应创建引擎的任何组件");
        assertEquals(0, context.getBeanNamesForType(com.zhangfuxing.profileservice.filetransfer.storage.StorageRegistry.class).length);
        assertEquals(0, context.getBeanNamesForType(com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties.class).length);
    }

    @Test
    void transferRoutesAreAbsent() throws Exception {
        assertEquals(404, send("/transfer/api/v1/storage/roots").statusCode());
        assertEquals(404, send("/transfer/index.html").statusCode());
    }

    @Test
    void gatewayStillServes() throws Exception {
        HttpResponse<String> health = send("/__gateway/health");
        assertEquals(200, health.statusCode());
        assertFalse(health.body().contains("transferConsoleUrl"), "关闭时不该给出控制台入口");
    }

    private HttpResponse<String> send(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
