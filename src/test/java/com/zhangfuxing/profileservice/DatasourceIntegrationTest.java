package com.zhangfuxing.profileservice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据源端点端到端测试：真实启动服务，用 SQLite 文件库验证「配置 SQL → 查询 → 模板渲染」全链路。
 *
 * <p>每个用例前重建 userinfo 表（不删库文件：连接池里的连接指向同一路径，删文件会让它们指向已删除的 inode）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("ds-test")
class DatasourceIntegrationTest {

    private static final String DB_URL = "jdbc:sqlite:target/test-db/commons.db";

    @Value("${local.server.port}")
    private int port;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** 准备两张固定数据：alice(30) 与 bob(25)。 */
    @BeforeEach
    void seedDatabase() throws Exception {
        Files.createDirectories(Path.of("target/test-db"));
        try (Connection connection = DriverManager.getConnection(DB_URL);
             Statement statement = connection.createStatement()) {
            statement.execute("drop table if exists userinfo");
            statement.execute("create table userinfo (username text, age integer)");
            statement.execute("insert into userinfo (username, age) values ('alice', 30)");
            statement.execute("insert into userinfo (username, age) values ('bob', 25)");
        }
    }

    @Test
    void listEndpointRendersRowsWithFreemarker() throws Exception {
        JsonNode body = get("/test/ds/list").body();

        assertEquals(200, body.get("status").asInt());
        assertEquals(2, body.get("count").asInt());
        JsonNode data = body.get("data");
        assertEquals(2, data.size());
        // 按 username 排序，alice 在前；age 必须是数字而不是字符串。
        assertEquals("alice", data.get(0).get("username").asString());
        assertTrue(data.get(0).get("age").isNumber());
        assertEquals(30, data.get(0).get("age").asInt());
    }

    @Test
    void queryParameterIsBoundInsteadOfConcatenated() throws Exception {
        JsonNode matched = get("/test/ds/filter?name=alice").body();
        assertEquals(1, matched.get("count").asInt());
        assertEquals("alice", matched.get("first").asString());

        // 注入串被当成普通字符串比较，证明参数走的是预编译绑定而不是拼接。
        String injection = URLEncoder.encode("alice' or '1'='1", StandardCharsets.UTF_8);
        JsonNode injected = get("/test/ds/filter?name=" + injection).body();
        assertEquals(0, injected.get("count").asInt());
    }

    @Test
    void structuredJsonCanReferenceResultSetDirectly() throws Exception {
        JsonNode body = get("/test/ds/raw").body();

        // max-rows: 1 → 只返回一行且标记截断
        assertEquals(1, body.get("total").asInt());
        assertTrue(body.get("truncated").asBoolean());
        JsonNode data = body.get("data");
        assertEquals(1, data.size());
        // age 倒序，alice 最大
        assertEquals("alice", data.get(0).get("username").asString());
    }

    private Response get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Response(response.statusCode(), objectMapper.readTree(response.body()));
    }

    /** 状态码 + 已解析 JSON 响应体。 */
    private record Response(int status, JsonNode body) {
    }
}
