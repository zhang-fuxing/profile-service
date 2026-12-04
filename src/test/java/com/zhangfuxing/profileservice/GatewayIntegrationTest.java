package com.zhangfuxing.profileservice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端测试：真实启动 Tomcat，用 JDK HttpClient 走完整链路（路由 → 参数 → 场景 → 渲染）。
 * 不依赖 MockMvc，避免框架测试工具版本差异，同时验证自定义 HandlerMapping 在真实 Servlet 容器中的行为。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class GatewayIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** 目录上传/登录用例的写目录，放在 target 下避免污染源码目录。 */
    @BeforeEach
    void resetWritableShareDirectories() throws Exception {
        resetDirectory(Path.of("target/test-share-write"));
        resetDirectory(Path.of("target/test-share-auth"));
        resetDirectory(Path.of("target/test-share-capped"));
        Files.writeString(Path.of("target/test-share-auth/seed.txt"), "auth-seed\n");
    }

    private void resetDirectory(Path dir) throws Exception {
        if (Files.exists(dir)) {
            try (var walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                        // 临时目录清理失败不影响用例
                    }
                });
            }
        }
        Files.createDirectories(dir);
    }

    @Test
    void jsonEndpointPreservesTypesAndAppliesDefaults() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/basic/1001?fields=all",
                Map.of("X-Tenant", "tenant-a", "X-Request-Id", "trace-abc"), null);

        assertEquals(200, response.statusCode());
        assertEquals("tenant-a", response.headers().firstValue("X-Echo").orElse(""));
        assertEquals("trace-abc", response.headers().firstValue("X-Trace-Id").orElse(""));

        JsonNode body = objectMapper.readTree(response.body());
        assertEquals(0, body.get("code").asInt());
        assertTrue(body.get("id").isNumber(), "数字占位符应保持数字类型");
        assertEquals(1001, body.get("id").asInt());
        assertEquals("all", body.get("fields").asText());
        assertEquals("test-basic", body.get("endpoint").asText());
        assertEquals("trace-abc", body.get("traceId").asText());
    }

    @Test
    void optionalQueryParamFallsBackToDefault() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/basic/7",
                Map.of("X-Tenant", "tenant-a"), null);
        assertEquals(200, response.statusCode());
        assertEquals("basic", objectMapper.readTree(response.body()).get("fields").asText());
    }

    @Test
    void missingRequiredHeaderUsesConfiguredStatus() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/basic/1", Map.of(), null);
        assertEquals(401, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("PARAM_REQUIRED", body.get("code").asText());
        assertEquals("tenant required", body.get("message").asText());
    }

    @Test
    void invalidPathVariableReturnsPatternError() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/basic/abc",
                Map.of("X-Tenant", "tenant-a"), null);
        assertEquals(400, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("PARAM_PATTERN", body.get("code").asText());
        assertFalse(body.get("traceId").asText().isEmpty());
    }

    @Test
    void contentNegotiationReturnsXmlVariant() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/accept",
                Map.of("Accept", "application/xml"), null);
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/xml"));
        assertTrue(response.body().contains("<format>xml</format>"));
    }

    @Test
    void unsupportedAcceptReturns406() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/accept",
                Map.of("Accept", "text/html"), null);
        assertEquals(406, response.statusCode());
        assertEquals("NOT_ACCEPTABLE", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void methodNotAllowedReturnsAllowHeader() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/basic/1", Map.of(), null);
        assertEquals(405, response.statusCode());
        assertTrue(response.headers().firstValue("Allow").orElse("").contains("GET"));
        assertEquals("METHOD_NOT_ALLOWED", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void unsupportedContentTypeReturns415() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/create",
                Map.of("Content-Type", "text/plain"), "hello");
        assertEquals(415, response.statusCode());
        assertEquals("UNSUPPORTED_MEDIA_TYPE", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void jsonBodyParamsAreResolvedTyped() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/create",
                Map.of("Content-Type", "application/json"),
                "{\"name\":\"Alice\",\"age\":30}");
        assertEquals(201, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("Alice", body.get("name").asText());
        assertEquals(30, body.get("age").asInt());
    }

    /** SOAP 信封：参数按元素名直接取，SOAP Body 会自动下钻。 */
    private static final String SOAP_ENVELOPE = """
            <?xml version="1.0" encoding="utf-8"?>
            <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
                           xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <soap:Body>
                <CallInterface xmlns="http://tempuri.org/">
                  <InterfaceCode>QUERY-USER</InterfaceCode>
                  <AccessAccount>demo</AccessAccount>
                  <Count>3</Count>
                  <Paramters>
                    <id>7</id>
                    <tags><tag>a</tag><tag>b</tag></tags>
                  </Paramters>
                </CallInterface>
              </soap:Body>
            </soap:Envelope>
            """;

    @Test
    void soapEnvelopeParamsAreResolvedByElementName() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/soap",
                Map.of("Content-Type", "text/xml; charset=utf-8"),
                SOAP_ENVELOPE);
        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("QUERY-USER", body.get("code").asText());
        assertEquals("demo", body.get("account").asText());
        assertEquals(3, body.get("count").asInt(), "in: XML 的 INT 参数应按类型转换");
        JsonNode parameters = objectMapper.readTree(body.get("param").asText());
        assertEquals("7", parameters.get("id").asText());
        assertEquals("b", parameters.get("tags").get("tag").get(1).asText());
        assertEquals(body.get("param").asText(), body.get("raw").asText(), "params 与 xml 占位符应取到同一子树");
        assertEquals("a", body.get("firstTag").asText());
    }

    @Test
    void soapMissingRequiredElementReturnsDeclaredStatus() throws Exception {
        String withoutCode = """
                <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">
                  <soap:Body>
                    <CallInterface><AccessAccount>demo</AccessAccount></CallInterface>
                  </soap:Body>
                </soap:Envelope>
                """;
        HttpResponse<String> response = exchange("POST", "/test/soap",
                Map.of("Content-Type", "application/soap+xml"), withoutCode);
        assertEquals(401, response.statusCode());
        assertEquals("PARAM_REQUIRED", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void invalidXmlBodyReturns400WhenEndpointDeclaresXmlParams() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/soap",
                Map.of("Content-Type", "text/xml"), "<not-xml");
        assertEquals(400, response.statusCode());
        assertEquals("INVALID_XML_BODY", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void soapClientAcceptStillGetsJsonWhenProducesDeclaresBoth() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/soap",
                Map.of("Content-Type", "text/xml", "Accept", "text/xml", "SOAPAction", "\"http://tempuri.org/CallInterface\""),
                SOAP_ENVELOPE);
        assertEquals(200, response.statusCode(), "produces 里声明 text/xml 后 Accept 不应再 406");
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals("QUERY-USER", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void xmlConditionSourceMatchesAndSupportsExistsFalse() throws Exception {
        HttpResponse<String> absent = exchange("POST", "/test/soap-scenario",
                Map.of("Content-Type", "text/xml"),
                "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body/></soap:Envelope>");
        assertEquals(500, absent.statusCode(), "exists: false 命中场景后应返回场景响应");
        assertEquals("PARAM_MISSING", objectMapper.readTree(absent.body()).get("code").asText());

        HttpResponse<String> present = exchange("POST", "/test/soap-scenario",
                Map.of("Content-Type", "text/xml"), SOAP_ENVELOPE);
        assertEquals(200, present.statusCode());
        assertTrue(objectMapper.readTree(present.body()).get("ok").asBoolean());
        assertEquals("QUERY-USER", objectMapper.readTree(present.body()).get("code").asText());
    }

    @Test
    void fileResponseStreamsWithDownloadHeaders() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/file?keyword=vip", Map.of(), null);
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("").contains("export-"));
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/csv"));
        assertTrue(response.body().startsWith("profileId,name,tenantId,keyword"));
        assertTrue(response.body().contains(",vip,"));
    }

    @Test
    void scenarioOverridesDefaultResponse() throws Exception {
        HttpResponse<String> ok = exchange("GET", "/test/scenario", Map.of(), null);
        assertEquals(200, ok.statusCode());
        assertEquals(0, objectMapper.readTree(ok.body()).get("code").asInt());

        HttpResponse<String> failure = exchange("GET", "/test/scenario",
                Map.of("X-Scenario", "boom"), null);
        assertEquals(500, failure.statusCode());
        assertEquals(500, objectMapper.readTree(failure.body()).get("code").asInt());
    }

    @Test
    void echoKeepsRequestBodyAndContentType() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/echo",
                Map.of("Content-Type", "application/xml"), "<id>1</id>");
        assertEquals(200, response.statusCode());
        assertEquals("<id>1</id>", response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").contains("application/xml"));
    }

    @Test
    void textResponseContainsTraceId() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/text",
                Map.of("X-Request-Id", "trace-text"), null);
        assertEquals(200, response.statusCode());
        assertEquals("trace=trace-text", response.body());
    }

    @Test
    void deleteReturns204() throws Exception {
        HttpResponse<String> response = exchange("DELETE", "/test/items/1", Map.of(), null);
        assertEquals(204, response.statusCode());
        assertTrue(response.body().isEmpty());
    }

    @Test
    void redirectReturnsLocation() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/redirect",
                Map.of("X-Request-Id", "trace-r"), null);
        assertEquals(302, response.statusCode());
        assertEquals("https://example.com/?trace=trace-r",
                response.headers().firstValue("Location").orElse(""));
    }

    @Test
    void formParamsAreResolved() throws Exception {
        HttpResponse<String> response = exchange("POST", "/test/form",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "username=alice");
        assertEquals(200, response.statusCode());
        assertEquals("alice", objectMapper.readTree(response.body()).get("username").asText());
    }

    @Test
    void missingHeaderRendersNullLiteral() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/headers", Map.of(), null);
        assertEquals(200, response.statusCode(), "请求头缺失不应导致占位符报错");
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.get("present").isNull(), "结构化 JSON 中缺失请求头应输出 null");
        assertTrue(body.get("missing").isNull());
        assertTrue(body.get("caseInsensitive").isNull());
        assertTrue(body.get("declared").isNull(), "声明为 HEADER 的可选参数缺失同样输出 null");
        assertEquals("fallback", body.get("fallback").asText(), "配置了 :- 兜底时优先用兜底值");
        assertEquals("null", response.headers().firstValue("X-Client").orElse(""),
                "非结构化场景（响应头）输出字符串 null");
    }

    @Test
    void headerPlaceholderIsCaseInsensitive() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/headers",
                Map.of("X-TENANT-ID", "tenant-a"), null);
        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("tenant-a", body.get("present").asText());
        assertEquals("tenant-a", body.get("caseInsensitive").asText());
        assertEquals("tenant-a", body.get("declared").asText());
        assertTrue(body.get("missing").isNull());
    }

    @Test
    void unknownPathReturnsUnified404() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/unknown", Map.of(), null);
        assertEquals(404, response.statusCode());
        assertEquals("NOT_FOUND", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void headRequestIsAllowedOnGetRoute() throws Exception {
        HttpResponse<String> response = exchange("HEAD", "/test/basic/1",
                Map.of("X-Tenant", "tenant-a"), null);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().isEmpty());
    }

    @Test
    void adminEndpointListsConfigAndReloads() throws Exception {
        HttpResponse<String> list = exchange("GET", "/__gateway/endpoints", Map.of(), null);
        assertEquals(200, list.statusCode());
        JsonNode body = objectMapper.readTree(list.body());
        assertEquals(35, body.get("endpointCount").asInt(), "test profile 应只加载测试接口文件");
        assertTrue(list.body().contains("test-basic"));

        JsonNode endpoints = body.get("endpoints");
        assertTrue(endpoints.isArray() && endpoints.size() == 35);
        for (JsonNode endpoint : endpoints) {
            assertEquals("test-endpoints.yml", endpoint.get("sourceFile").asText(),
                    "每个接口都应标注来源文件，便于管理台按来源过滤");
        }

        HttpResponse<String> reload = exchange("POST", "/__gateway/reload", Map.of(), null);
        assertEquals(200, reload.statusCode());
        assertTrue(objectMapper.readTree(reload.body()).get("reloaded").asBoolean());

        HttpResponse<String> openapi = exchange("GET", "/__gateway/openapi.json", Map.of(), null);
        assertEquals(200, openapi.statusCode());
        assertTrue(objectMapper.readTree(openapi.body()).get("paths").has("/test/basic/{id}"));
    }

    @Test
    void adminConsolePageIsServed() throws Exception {
        // /ui 没有尾斜杠时必须先跳转，否则页面里的 ./assets 会解析到上一级
        HttpResponse<String> entry = exchange("GET", "/__gateway/ui", Map.of(), null);
        assertEquals(302, entry.statusCode());
        assertEquals("/__gateway/ui/", entry.headers().firstValue("Location").orElse(""));

        HttpResponse<String> page = exchange("GET", "/__gateway/ui/", Map.of(), null);
        assertEquals(200, page.statusCode());
        assertTrue(page.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        assertTrue(page.body().contains("管理控制台"));
        assertTrue(page.body().contains("id=\"app\""), "应返回单页应用外壳");

        HttpResponse<String> root = exchange("GET", "/__gateway", Map.of(), null);
        assertEquals(302, root.statusCode(), "管理前缀根路径也应能打开控制台");
        assertEquals("/__gateway/ui/", root.headers().firstValue("Location").orElse(""));
    }

    @Test
    void corsPreflightIsHandled() throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Origin", "http://localhost:5173");
        headers.put("Access-Control-Request-Method", "GET");
        HttpResponse<String> response = exchange("OPTIONS", "/test/basic/1", headers, null);
        assertEquals(200, response.statusCode());
        assertEquals("http://localhost:5173",
                response.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
    }

    @Test
    void runtimeToggleDisablesEndpoint() throws Exception {
        HttpResponse<String> off = exchange("POST", "/__gateway/endpoints/test-text/enabled?enabled=false",
                Map.of(), null);
        assertEquals(200, off.statusCode());
        assertFalse(objectMapper.readTree(off.body()).get("enabled").asBoolean());
        try {
            HttpResponse<String> blocked = exchange("GET", "/test/text", Map.of(), null);
            assertEquals(503, blocked.statusCode());
            assertEquals("ENDPOINT_DISABLED", objectMapper.readTree(blocked.body()).get("code").asText());
        } finally {
            exchange("POST", "/__gateway/endpoints/test-text/enabled?enabled=true", Map.of(), null);
        }
        assertEquals(200, exchange("GET", "/test/text", Map.of(), null).statusCode());
    }

    @Test
    void faultInjectionCanBeForcedAndBypassed() throws Exception {
        exchange("POST", "/__gateway/fault?error-rate=1.0", Map.of(), null);
        try {
            HttpResponse<String> failed = exchange("GET", "/test/text", Map.of(), null);
            assertEquals(503, failed.statusCode());
            assertEquals("FAULT_INJECTED", objectMapper.readTree(failed.body()).get("code").asText());

            HttpResponse<String> bypass = exchange("GET", "/test/text",
                    Map.of("X-Mock-Fault", "off"), null);
            assertEquals(200, bypass.statusCode());
        } finally {
            exchange("POST", "/__gateway/fault?reset=true", Map.of(), null);
        }
    }

    @Test
    void statefulStoreSupportsCrud() throws Exception {
        HttpResponse<String> created = exchange("POST", "/test/store/profiles",
                Map.of("Content-Type", "application/json"),
                "{\"profileId\":\"p-1\",\"name\":\"Alice\"}");
        assertEquals(201, created.statusCode());
        JsonNode createdBody = objectMapper.readTree(created.body());
        assertEquals("p-1", createdBody.get("item").get("profileId").asText());
        assertTrue(createdBody.get("total").asInt() >= 1);
        HttpResponse<String> list = exchange("GET", "/test/store/profiles", Map.of(), null);
        assertEquals(200, list.statusCode());
        assertTrue(objectMapper.readTree(list.body()).get("items").isArray());

        HttpResponse<String> fetched = exchange("GET", "/test/store/profiles/p-1", Map.of(), null);
        assertEquals("Alice", objectMapper.readTree(fetched.body()).get("item").get("name").asText());

        HttpResponse<String> updated = exchange("PUT", "/test/store/profiles/p-1",
                Map.of("Content-Type", "application/json"), "{\"name\":\"Bob\"}");
        assertEquals(200, updated.statusCode());
        assertEquals("Bob", objectMapper.readTree(updated.body()).get("item").get("name").asText());

        assertEquals(204, exchange("DELETE", "/test/store/profiles/p-1", Map.of(), null).statusCode());
        HttpResponse<String> missing = exchange("GET", "/test/store/profiles/p-1", Map.of(), null);
        assertEquals(404, missing.statusCode());
        assertEquals("STORE_ITEM_NOT_FOUND", objectMapper.readTree(missing.body()).get("code").asText());
    }

    @Test
    void proxyForwardsToUpstream() throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Upstream", "http://127.0.0.1:" + port);
        headers.put("X-Request-Id", "proxy-trace");
        HttpResponse<String> response = exchange("GET", "/test/proxy", headers, null);
        assertEquals(200, response.statusCode());
        assertEquals("trace=proxy-trace", response.body());
    }

    @Test
    void requestRecordingProducesReplayConfig() throws Exception {
        exchange("GET", "/test/text", Map.of("X-Request-Id", "rec-trace"), null);

        HttpResponse<String> list = exchange("GET", "/__gateway/requests?q=/test/text&limit=5",
                Map.of(), null);
        assertEquals(200, list.statusCode());
        JsonNode items = objectMapper.readTree(list.body()).get("items");
        assertTrue(items.size() >= 1);
        long id = items.get(0).get("id").asLong();
        assertEquals("/test/text", items.get(0).get("path").asText());

        HttpResponse<String> detail = exchange("GET", "/__gateway/requests/" + id, Map.of(), null);
        assertEquals(200, detail.statusCode());
        JsonNode body = objectMapper.readTree(detail.body());
        assertEquals("rec-trace", body.get("traceId").asText());
        String yaml = body.get("yaml").asText();
        assertTrue(yaml.contains("path: /test/text"));
        assertTrue(yaml.contains("trace=rec-trace"));
        assertTrue(yaml.contains("methods: [GET]"));
    }

    @Test
    void recordingCanCaptureFullBodyAndPersistToDisk() throws Exception {
        java.nio.file.Path dir = java.nio.file.Path.of("target/test-recordings");
        if (java.nio.file.Files.exists(dir)) {
            try (var files = java.nio.file.Files.list(dir)) {
                for (java.nio.file.Path file : files.toList()) {
                    java.nio.file.Files.deleteIfExists(file);
                }
            }
        }

        String marker = "FULL-BODY-" + "x".repeat(6000);
        HttpResponse<String> echo = exchange("POST", "/test/echo",
                Map.of("Content-Type", "text/plain"), marker);
        assertEquals(200, echo.statusCode());

        HttpResponse<String> list = exchange("GET", "/__gateway/requests?q=/test/echo&limit=1",
                Map.of(), null);
        JsonNode item = objectMapper.readTree(list.body()).get("items").get(0);
        long id = item.get("id").asLong();
        HttpResponse<String> detail = exchange("GET", "/__gateway/requests/" + id, Map.of(), null);
        JsonNode body = objectMapper.readTree(detail.body());
        assertEquals(marker, body.get("requestBody").asText());
        assertEquals(marker, body.get("responseBody").asText());

        HttpResponse<String> recording = exchange("GET", "/__gateway/recording", Map.of(), null);
        JsonNode config = objectMapper.readTree(recording.body());
        assertTrue(config.get("fullCapture").asBoolean());
        assertTrue(config.get("persistEnabled").asBoolean());
        assertEquals(0, config.get("effectiveMaxBodyChars").asInt());

        StringBuilder archived = new StringBuilder();
        try (var files = java.nio.file.Files.list(dir)) {
            for (java.nio.file.Path file : files.toList()) {
                archived.append(java.nio.file.Files.readString(file));
            }
        }
        assertTrue(archived.toString().contains(marker), "落盘文件应包含完整的 6000 字符请求体");
        assertTrue(archived.toString().contains("replayYaml"));
    }

    @Test
    void fakePlaceholdersGeneratePlausibleData() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/fake", Map.of(), null);
        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.get("name").asText().length() >= 2);
        assertTrue(body.get("phone").asText().matches("1[3-9]\\d{9}"));
        assertTrue(body.get("idCard").asText().matches("\\d{17}[0-9X]"));
        assertEquals(java.time.LocalDate.now().minusDays(30).toString(), body.get("birthday").asText());
        assertEquals(java.time.LocalDate.now().toString(), body.get("today").asText());
        assertEquals(java.time.LocalDate.now().plusDays(7)
                .format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE), body.get("compact").asText());
    }

    @Test
    void spelExpressionsEvaluateWithRequestVariables() throws Exception {
        HttpResponse<String> defaults = exchange("GET", "/test/spel", Map.of(), null);
        assertEquals(200, defaults.statusCode(), defaults.body());
        JsonNode body = objectMapper.readTree(defaults.body());
        assertEquals("adult", body.get("level").asText(), "默认 age=18 应命中 adult");
        assertEquals(19, body.get("nextAge").asInt(), "SpEL 数字运算应保留数值类型");
        assertEquals("hello guest", body.get("greeting").asText());
        assertEquals("GUEST", body.get("upper").asText());
        assertFalse(body.get("vip").asBoolean());

        HttpResponse<String> vip = exchange("GET", "/test/spel?age=17&name=VIP-user", Map.of(), null);
        assertEquals(200, vip.statusCode());
        JsonNode vipBody = objectMapper.readTree(vip.body());
        assertEquals("minor", vipBody.get("level").asText());
        assertEquals(18, vipBody.get("nextAge").asInt());
        assertEquals("hello VIP-user", vipBody.get("greeting").asText());
        assertEquals("VIP-USER", vipBody.get("upper").asText());
        assertTrue(vipBody.get("vip").asBoolean());
        assertTrue(vipBody.get("traceId").asText().length() > 0);
    }

    @Test
    void xmlArrayItemNameIsConfigurable() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/xml-items", Map.of(), null);
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("<items>"));
        assertTrue(response.body().contains("<record>"));
        assertTrue(response.body().contains("<name>alpha</name>"));
        assertFalse(response.body().contains("<item>"));
    }

    @Test
    void duplicateQueryParametersExposeAllValues() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/query-multi?tag=a&tag=b&tag=c", Map.of(), null);
        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("a", body.get("first").asText());
        assertEquals("b", body.get("second").asText());
        assertEquals(3, body.get("all").size());
        assertEquals("c", body.get("all").get(2).asText());
    }

    @Test
    void multipartUploadExposesFieldsAndFileMetadata() throws Exception {
        String boundary = "----gatewayTestBoundary";
        String payload = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"title\"\r\n\r\n"
                + "hello upload\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"avatar\"; filename=\"note.txt\"\r\n"
                + "Content-Type: text/plain\r\n\r\n"
                + "file-body-123\r\n"
                + "--" + boundary + "--\r\n";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/test/upload"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("hello upload", body.get("title").asText());
        assertEquals("note.txt", body.get("filename").asText());
        assertEquals("file-body-123".length(), body.get("size").asInt());
        assertTrue(body.get("contentType").asText().startsWith("text/plain"));
        assertEquals("file-body-123", body.get("preview").asText());
    }

    @Test
    void fileTemplateEncodingCanBeOverridden() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/test/file-gbk"))
                .timeout(Duration.ofSeconds(15)).GET().build();
        byte[] bytes = client.send(request, HttpResponse.BodyHandlers.ofByteArray()).body();
        String expected = "你好 GBK 编码\n第二行：示例";
        assertArrayEquals(expected.getBytes(java.nio.charset.Charset.forName("GBK")), bytes);
    }

    @Test
    void directoryListingRendersHtmlAndFiltersHiddenFiles() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/share/", Map.of(), null);

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        assertTrue(response.body().contains("hello.txt"));
        assertTrue(response.body().contains("nested.txt") || response.body().contains("sub"));
        assertTrue(response.body().contains("说明文档.txt"));
        assertFalse(response.body().contains(".secret.txt"), "隐藏文件不应出现在列表中");
    }

    @Test
    void directoryFileDownloadUsesAttachmentAndGuessedContentType() throws Exception {
        HttpResponse<byte[]> response = exchangeBytes("/test/share/sub/nested.txt");

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment"));
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("").contains("nested.txt"));
        assertEquals("nested-content-42\n", new String(response.body(), StandardCharsets.UTF_8));
    }

    @Test
    void directoryFileCanBePreviewedInline() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/share/hello.txt?download=false", Map.of(), null);

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("").startsWith("inline"));
        assertEquals("hello-share\n", response.body());
    }

    @Test
    void directoryUrlRedirectsToTrailingSlash() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/share/sub", Map.of(), null);

        assertEquals(302, response.statusCode());
        assertTrue(response.headers().firstValue("Location").orElse("").endsWith("/test/share/sub/"));
    }

    @Test
    void directoryRejectsPathTraversal() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/share/%2e%2e/CONFIG-NOT-ALLOWED.txt", Map.of(), null);

        assertEquals(403, response.statusCode());
        assertEquals("DIRECTORY_TRAVERSAL", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void directoryFilenameSupportsChinese() throws Exception {
        HttpResponse<String> response = exchange("GET",
                "/test/share/%E8%AF%B4%E6%98%8E%E6%96%87%E6%A1%A3.txt", Map.of(), null);

        assertEquals(200, response.statusCode());
        assertEquals("中文文件名下载测试\n", response.body());
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("")
                .contains("filename*=UTF-8''"));
    }

    @Test
    void directoryFileSupportsRangeRequests() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/share/hello.txt",
                Map.of("Range", "bytes=0-4"), null);

        assertEquals(206, response.statusCode());
        assertEquals("hello", response.body());
        assertEquals("bytes 0-4/12", response.headers().firstValue("Content-Range").orElse(""));
        assertEquals("bytes", response.headers().firstValue("Accept-Ranges").orElse(""));
    }

    @Test
    void directoryFileSupportsEtagRevalidation() throws Exception {
        HttpResponse<String> first = exchange("GET", "/test/share/hello.txt", Map.of(), null);
        assertEquals(200, first.statusCode());
        String etag = first.headers().firstValue("ETag").orElse("");
        assertFalse(etag.isEmpty());

        HttpResponse<String> second = exchange("GET", "/test/share/hello.txt",
                Map.of("If-None-Match", etag), null);
        assertEquals(304, second.statusCode());
        assertTrue(second.body().isEmpty());
    }

    @Test
    void directoryCanBeDownloadedAsZip() throws Exception {
        HttpResponse<byte[]> response = exchangeBytes("/test/share/sub/?download=zip");

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/zip"));
        assertTrue(response.headers().firstValue("Content-Disposition").orElse("").contains("sub.zip"));
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(response.body()))) {
            ZipEntry entry = zip.getNextEntry();
            assertEquals("nested.txt", entry.getName());
            assertEquals("nested-content-42\n", new String(zip.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void directoryIndexFileIsServedInsteadOfListing() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/share/with-index/", Map.of(), null);

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        assertTrue(response.body().contains("index-page"));
        assertFalse(response.body().contains("目录列表"));
    }

    @Test
    void hiddenDirectoryFileCannotBeAccessedDirectly() throws Exception {
        HttpResponse<String> response = exchange("GET", "/test/share/.secret.txt", Map.of(), null);

        assertEquals(403, response.statusCode());
        assertEquals("DIRECTORY_HIDDEN", objectMapper.readTree(response.body()).get("code").asText());
    }

    @Test
    void directoryUploadStoresFileAndRejectsReadOnlyShare() throws Exception {
        HttpResponse<String> upload = exchangeMultipart("/test/share-write/", "file", "上传测试.txt",
                "uploaded-content\n".getBytes(StandardCharsets.UTF_8));

        assertEquals(303, upload.statusCode(), upload.body());
        assertTrue(upload.headers().firstValue("Location").orElse("").endsWith("/test/share-write/"));
        assertEquals("uploaded-content\n",
                Files.readString(Path.of("target/test-share-write/上传测试.txt")));

        HttpResponse<String> download = exchange("GET",
                "/test/share-write/%E4%B8%8A%E4%BC%A0%E6%B5%8B%E8%AF%95.txt?download=false",
                Map.of(), null);
        assertEquals(200, download.statusCode());
        assertEquals("uploaded-content\n", download.body());

        HttpResponse<String> listing = exchange("GET", "/test/share-write/", Map.of(), null);
        assertEquals(200, listing.statusCode());
        assertTrue(listing.body().contains("id=\"upload-form\""), "开启 upload 后列表页应出现上传表单");
        assertTrue(listing.body().contains("id=\"mkdir-form\""), "开启 mkdir 后列表页应出现新建目录表单");
        assertTrue(listing.body().contains("id=\"upload-dialog\""), "上传组件应收在弹窗里");
        assertTrue(listing.body().contains("id=\"upload-open\""), "列表页应有打开上传弹窗的按钮");
        assertTrue(listing.body().contains("id=\"mkdir-dialog\""), "新建目录应收在弹窗里");
        assertTrue(listing.body().contains("id=\"mkdir-open\""), "列表页应有打开新建目录弹窗的按钮");
        assertTrue(listing.body().contains("data-action-url=\"/test/share-write/\""), listing.body());
        assertTrue(listing.body().contains("/gateway/directory.js"));
        assertTrue(listing.body().contains("id=\"upload-dropzone\""), "上传弹窗内应为可拖拽的 dropzone");
        assertTrue(listing.body().contains("<kbd>V</kbd>"), "上传区应提示 Ctrl+V 粘贴上传");
        assertTrue(listing.body().contains("data-max-upload-bytes=\"0\""),
                "上传表单应把单文件上限下发给前端预校验（0 表示不限）");
        assertTrue(listing.body().contains("a/b/c"), "新建目录弹窗应提示支持多级目录");
        assertTrue(listing.headers().firstValue("Content-Security-Policy").orElse("")
                .contains("script-src 'self'"));

        HttpResponse<String> script = exchange("GET", "/gateway/directory.js", Map.of(), null);
        assertEquals(200, script.statusCode());
        assertTrue(script.body().contains("addEventListener('paste'"), "目录脚本应支持剪贴板粘贴上传");
        assertTrue(script.body().contains("'drop'") || script.body().contains("\"drop\""),
                "目录脚本应支持拖拽上传");

        HttpResponse<String> readOnly = exchange("GET", "/test/share/", Map.of(), null);
        assertEquals(200, readOnly.statusCode());
        assertFalse(readOnly.body().contains("id=\"upload-dropzone\""), "只读目录不应出现上传区");
        assertFalse(readOnly.body().contains("id=\"upload-open\""), "只读目录不应出现上传按钮");

        HttpResponse<String> denied = exchangeMultipart("/test/share/", "file", "blocked.txt",
                "no\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(403, denied.statusCode());
        assertEquals("DIRECTORY_UPLOAD_DISABLED", objectMapper.readTree(denied.body()).get("code").asText());
    }

    @Test
    void directoryMkdirCreatesSubdirectoryAndRejectsUnsafeNames() throws Exception {
        HttpResponse<String> created = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name=" + URLEncoder.encode("新建目录", StandardCharsets.UTF_8));
        assertEquals(303, created.statusCode(), created.body());
        assertTrue(Files.isDirectory(Path.of("target/test-share-write/新建目录")));

        HttpResponse<String> traversal = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name=" + URLEncoder.encode("../escape", StandardCharsets.UTF_8));
        assertEquals(400, traversal.statusCode(), traversal.body());
        assertEquals("DIRECTORY_NAME_INVALID", objectMapper.readTree(traversal.body()).get("code").asText());

        HttpResponse<String> hidden = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name=.hidden-dir");
        assertEquals(403, hidden.statusCode(), hidden.body());
        assertEquals("DIRECTORY_HIDDEN", objectMapper.readTree(hidden.body()).get("code").asText());
    }

    @Test
    void directoryMkdirCreatesNestedLevelsAndReusesExistingOnes() throws Exception {
        HttpResponse<String> nested = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name="
                        + URLEncoder.encode("多级/子目录/leaf", StandardCharsets.UTF_8));
        assertEquals(303, nested.statusCode(), nested.body());
        assertTrue(Files.isDirectory(Path.of("target/test-share-write/多级/子目录/leaf")));

        // 反斜杠同样按分隔符处理，多余斜杠产生的空段忽略
        HttpResponse<String> backslash = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name=" + URLEncoder.encode("win\\path//leaf", StandardCharsets.UTF_8));
        assertEquals(303, backslash.statusCode(), backslash.body());
        assertTrue(Files.isDirectory(Path.of("target/test-share-write/win/path/leaf")));

        // 已存在的层级直接复用，重复提交保持幂等
        HttpResponse<String> again = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name="
                        + URLEncoder.encode("多级/子目录/leaf", StandardCharsets.UTF_8));
        assertEquals(303, again.statusCode(), again.body());

        HttpResponse<String> escape = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name=" + URLEncoder.encode("多级/../escape", StandardCharsets.UTF_8));
        assertEquals(400, escape.statusCode(), escape.body());
        assertEquals("DIRECTORY_NAME_INVALID", objectMapper.readTree(escape.body()).get("code").asText());

        HttpResponse<String> hiddenSegment = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name=.hidden/nested");
        assertEquals(403, hiddenSegment.statusCode(), hiddenSegment.body());
        assertEquals("DIRECTORY_HIDDEN", objectMapper.readTree(hiddenSegment.body()).get("code").asText());
        assertFalse(Files.exists(Path.of("target/test-share-write/.hidden")));

        Files.writeString(Path.of("target/test-share-write/blocking.txt"), "x\n");
        HttpResponse<String> fileConflict = exchange("POST", "/test/share-write/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=mkdir&name=" + URLEncoder.encode("blocking.txt/child", StandardCharsets.UTF_8));
        assertEquals(409, fileConflict.statusCode(), fileConflict.body());
        assertEquals("DIRECTORY_NAME_EXISTS", objectMapper.readTree(fileConflict.body()).get("code").asText());
    }

    @Test
    void directoryAuthShowsLoginPageAndAcceptsRsaEncryptedPassword() throws Exception {
        HttpResponse<String> anonymous = exchange("GET", "/test/share-auth/", Map.of(), null);
        assertEquals(200, anonymous.statusCode());
        assertTrue(anonymous.body().contains("需要登录"));
        assertTrue(anonymous.body().contains("id=\"login-form\""));
        assertTrue(anonymous.body().contains("action=\"/test/share-auth/\""));
        assertTrue(anonymous.body().contains("/gateway/directory-login.js"));
        assertTrue(anonymous.body().contains("/gateway/vendor/forge.min.js"),
                "密码加密应使用内置前端库，而不是依赖 WebCrypto 安全上下文");
        assertTrue(anonymous.headers().firstValue("Set-Cookie").orElse("").isEmpty());
        String publicKey = extractPublicKey(anonymous.body());
        assertFalse(publicKey.isEmpty(), "登录页应下发 RSA 公钥");

        HttpResponse<String> login = exchange("POST", "/test/share-auth/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=login&username=demo&password-algorithm=rsa-oaep-sha256&password="
                        + URLEncoder.encode(encryptPassword(publicKey, "demo-secret"), StandardCharsets.UTF_8));
        assertEquals(303, login.statusCode(), login.body());
        String setCookie = login.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(setCookie.startsWith("GW_DIR_"), setCookie);
        assertTrue(setCookie.contains("HttpOnly"));
        String cookie = setCookie.substring(0, setCookie.indexOf(';'));

        HttpResponse<String> listing = exchange("GET", "/test/share-auth/", Map.of("Cookie", cookie), null);
        assertEquals(200, listing.statusCode());
        assertTrue(listing.body().contains("seed.txt"));

        HttpResponse<String> upload = exchangeMultipart("/test/share-auth/", "file", "with-session.txt",
                "session-upload\n".getBytes(StandardCharsets.UTF_8), cookie);
        assertEquals(303, upload.statusCode(), upload.body());
        assertEquals("session-upload\n", Files.readString(Path.of("target/test-share-auth/with-session.txt")));

        HttpResponse<String> anonymousUpload = exchangeMultipart("/test/share-auth/", "file", "no-session.txt",
                "denied\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(401, anonymousUpload.statusCode(), anonymousUpload.body());
        assertEquals("DIRECTORY_UNAUTHORIZED",
                objectMapper.readTree(anonymousUpload.body()).get("code").asText());
    }

    @Test
    void directoryAuthRejectsWrongPasswordAndPlaintextPayload() throws Exception {
        HttpResponse<String> page = exchange("GET", "/test/share-auth/", Map.of(), null);
        String publicKey = extractPublicKey(page.body());

        HttpResponse<String> wrong = exchange("POST", "/test/share-auth/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=login&username=demo&password-algorithm=rsa-oaep-sha256&password="
                        + URLEncoder.encode(encryptPassword(publicKey, "wrong-secret"), StandardCharsets.UTF_8));
        assertEquals(401, wrong.statusCode(), wrong.body());
        assertTrue(wrong.body().contains("用户名或密码不正确"));

        HttpResponse<String> plaintext = exchange("POST", "/test/share-auth/",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                "action=login&username=demo&password=demo-secret");
        assertEquals(400, plaintext.statusCode(), plaintext.body());
        assertEquals("DIRECTORY_PASSWORD_NOT_ENCRYPTED",
                objectMapper.readTree(plaintext.body()).get("code").asText());
    }

    private String extractPublicKey(String html) {
        Matcher matcher = Pattern.compile("data-public-key=\"([^\"]+)\"").matcher(html);
        return matcher.find() ? matcher.group(1) : "";
    }

    /** 与登录页 node-forge 一致的 RSA-OAEP-SHA256 加密（摘要与 MGF1 都用 SHA-256）。 */
    private String encryptPassword(String publicKeyBase64, String password) throws Exception {
        PublicKey key = KeyFactory.getInstance("RSA").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)));
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new OAEPParameterSpec(
                "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        return Base64.getEncoder().encodeToString(cipher.doFinal(password.getBytes(StandardCharsets.UTF_8)));
    }

    private HttpResponse<String> exchangeMultipart(String path, String field, String filename, byte[] content)
            throws Exception {
        return exchangeMultipart(path, field, filename, content, null);
    }

    /** 目录流式上传：请求体就是文件字节，不走 multipart。 */
    private HttpResponse<String> exchangeStream(String path, byte[] content, String cookie) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(content));
        if (cookie != null) {
            builder.header("Cookie", cookie);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void directoryStreamingUploadAcceptsLargeFilesAndEnforcesOwnLimit() throws Exception {
        // 3 MB，超过 gateway.max-body-bytes 的默认 2 MB：流式通道不应被它挡住
        byte[] payload = new byte[3 * 1024 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 31);
        }
        HttpResponse<String> upload = exchangeStream(
                "/test/share-write/?action=upload&filename="
                        + URLEncoder.encode("大文件.bin", StandardCharsets.UTF_8), payload, null);
        assertEquals(303, upload.statusCode(), upload.body());
        Path stored = Path.of("target/test-share-write/大文件.bin");
        assertTrue(Files.isRegularFile(stored));
        assertEquals(payload.length, Files.size(stored));
        assertArrayEquals(payload, Files.readAllBytes(stored));

        // 覆盖开关生效：同一个文件再传一次（overwrite=true）仍然成功
        HttpResponse<String> again = exchangeStream(
                "/test/share-write/?action=upload&filename="
                        + URLEncoder.encode("大文件.bin", StandardCharsets.UTF_8),
                "rewritten".getBytes(StandardCharsets.UTF_8), null);
        assertEquals(303, again.statusCode(), again.body());
        assertEquals("rewritten", Files.readString(stored));

        // directory.max-upload-bytes 仍然生效，半成品不能留下
        HttpResponse<String> tooLarge = exchangeStream(
                "/test/share-capped/?action=upload&filename=too-big.bin",
                new byte[1024 * 1024 + 1], null);
        assertEquals(413, tooLarge.statusCode(), tooLarge.body());
        assertEquals("DIRECTORY_UPLOAD_TOO_LARGE",
                objectMapper.readTree(tooLarge.body()).get("code").asText());
        assertFalse(Files.exists(Path.of("target/test-share-capped/too-big.bin")));

        HttpResponse<String> invalid = exchangeStream(
                "/test/share-capped/?action=upload&filename="
                        + URLEncoder.encode("bad*name.bin", StandardCharsets.UTF_8),
                "x".getBytes(StandardCharsets.UTF_8), null);
        assertEquals(400, invalid.statusCode(), invalid.body());
        assertEquals("DIRECTORY_NAME_INVALID", objectMapper.readTree(invalid.body()).get("code").asText());

        // 只读目录即使带 action=upload 也应 403
        HttpResponse<String> denied = exchangeStream(
                "/test/share/?action=upload&filename=blocked.bin",
                "x".getBytes(StandardCharsets.UTF_8), null);
        assertEquals(403, denied.statusCode(), denied.body());
        assertEquals("DIRECTORY_UPLOAD_DISABLED", objectMapper.readTree(denied.body()).get("code").asText());

        // 没有 filename 时按 multipart 路径处理，请求体不是 multipart → 提示缺少文件
        HttpResponse<String> noFilename = exchangeStream(
                "/test/share-capped/?action=upload", "x".getBytes(StandardCharsets.UTF_8), null);
        assertEquals(400, noFilename.statusCode(), noFilename.body());
        assertEquals("DIRECTORY_UPLOAD_EMPTY",
                objectMapper.readTree(noFilename.body()).get("code").asText());
    }

    private HttpResponse<String> exchangeMultipart(String path,
                                                   String field,
                                                   String filename,
                                                   byte[] content,
                                                   String cookie) throws Exception {
        String boundary = "----gateway-test-boundary";
        byte[] head = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[head.length + content.length + tail.length];
        System.arraycopy(head, 0, body, 0, head.length);
        System.arraycopy(content, 0, body, head.length, content.length);
        System.arraycopy(tail, 0, body, head.length + content.length, tail.length);

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (cookie != null) {
            builder.header("Cookie", cookie);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void tokenAccessAcceptsHeaderQueryAndCookie() throws Exception {
        assertEquals(401, exchange("GET", "/test/secured/token", Map.of(), null).statusCode());

        assertEquals(401, exchange("GET", "/test/secured/token",
                Map.of("X-Access-Token", "wrong"), null).statusCode());

        HttpResponse<String> byHeader = exchange("GET", "/test/secured/token",
                Map.of("X-Access-Token", "test-token"), null);
        assertEquals(200, byHeader.statusCode());
        assertEquals("token", objectMapper.readTree(byHeader.body()).get("scope").asText());

        HttpResponse<String> byQuery = exchange("GET",
                "/test/secured/token?access_token=test-token", Map.of(), null);
        assertEquals(200, byQuery.statusCode());

        HttpResponse<String> byCookie = exchange("GET", "/test/secured/token",
                Map.of("Cookie", "GW_ACCESS_TOKEN=test-token"), null);
        assertEquals(200, byCookie.statusCode());
    }

    @Test
    void basicAuthRejectsMissingOrWrongCredentials() throws Exception {
        HttpResponse<String> missing = exchange("GET", "/test/secured/basic", Map.of(), null);
        assertEquals(401, missing.statusCode());
        assertTrue(missing.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Basic"));

        String good = "Basic " + Base64.getEncoder()
                .encodeToString("demo:demo123".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, exchange("GET", "/test/secured/basic",
                Map.of("Authorization", good), null).statusCode());

        String bad = "Basic " + Base64.getEncoder()
                .encodeToString("demo:wrong".getBytes(StandardCharsets.UTF_8));
        assertEquals(401, exchange("GET", "/test/secured/basic",
                Map.of("Authorization", bad), null).statusCode());
    }

    @Test
    void ipAllowListGrantsLocalAndRejectsOtherRanges() throws Exception {
        assertEquals(200, exchange("GET", "/test/secured/ip", Map.of(), null).statusCode());

        HttpResponse<String> denied = exchange("GET", "/test/secured/ip-deny", Map.of(), null);
        assertEquals(403, denied.statusCode());
        assertEquals("ACCESS_IP_FORBIDDEN", objectMapper.readTree(denied.body()).get("code").asText());
    }

    @Test
    void replaysRecordedRequestAndEvaluatesAssertions() throws Exception {
        assertEquals(200, exchange("GET", "/test/assert/pass", Map.of(), null).statusCode());

        HttpResponse<String> list = exchange("GET",
                "/__gateway/requests?limit=10&q=/test/assert/pass", Map.of(), null);
        assertEquals(200, list.statusCode());
        JsonNode items = objectMapper.readTree(list.body()).get("items");
        assertTrue(items.size() >= 1);
        long id = items.get(0).get("id").asLong();

        HttpResponse<String> replay = exchange("POST",
                "/__gateway/requests/" + id + "/replay", Map.of(), null);
        assertEquals(200, replay.statusCode(), replay.body());
        JsonNode result = objectMapper.readTree(replay.body());
        assertTrue(result.get("ok").asBoolean(), replay.body());
        assertEquals(200, result.get("status").asInt());
        assertEquals(5, result.get("assertions").size());
        assertTrue(result.get("assertions").get(0).get("passed").asBoolean());
    }

    private HttpResponse<byte[]> exchangeBytes(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> exchange(String method,
                                          String path,
                                          Map<String, String> headers,
                                          String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        headers.forEach(builder::header);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}



