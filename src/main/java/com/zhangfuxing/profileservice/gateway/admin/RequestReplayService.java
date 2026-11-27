package com.zhangfuxing.profileservice.gateway.admin;

import com.zhangfuxing.profileservice.gateway.core.GatewayRegistry;
import com.zhangfuxing.profileservice.gateway.core.RequestRecorder;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 把一条请求记录在服务本机重放一次，并用端点 assertions 校验实际响应。
 * 只重放非敏感请求头；录制时被打码的 Authorization/Cookie 等不会带回。
 */
@Component
public class RequestReplayService {

    private static final Set<String> SKIPPED_HEADERS = Set.of(
            "host", "content-length", "transfer-encoding", "connection", "expect", "upgrade");

    private final RequestRecorder recorder;

    private final GatewayRegistry registry;

    private final ResponseAssertionEvaluator evaluator;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public RequestReplayService(RequestRecorder recorder,
                                GatewayRegistry registry,
                                ResponseAssertionEvaluator evaluator) {
        this.recorder = recorder;
        this.registry = registry;
        this.evaluator = evaluator;
    }

    public ReplayResult replay(long id, String baseUri) {
        RequestRecorder.RequestRecord record = recorder.find(id);
        if (record == null) {
            throw new GatewayException(404, "REQUEST_NOT_FOUND", "请求记录不存在: " + id);
        }
        String url = baseUri + record.path() + (record.query().isBlank() ? "" : "?" + record.query());
        long start = System.nanoTime();
        HttpResponse<String> response;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15));
            for (Map.Entry<String, String> header : record.requestHeaders().entrySet()) {
                String name = header.getKey();
                String value = header.getValue();
                if (name == null || value == null || value.isBlank() || "[redacted]".equals(value)) {
                    continue;
                }
                if (SKIPPED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                builder.header(name, value);
            }
            HttpRequest.BodyPublisher publisher = record.requestBody() == null
                    || record.requestBody().isBlank()
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(record.requestBody(), StandardCharsets.UTF_8);
            builder.method(record.method(), publisher);
            response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            return new ReplayResult(false, record.status(), 0, "", 0, "",
                    List.of(), "重放失败：" + ex.getMessage());
        }
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        String body = response.body() == null ? "" : response.body();
        EndpointDefinition endpoint = findEndpoint(record.endpointId());
        List<ResponseAssertionEvaluator.AssertionResult> assertions = evaluator.evaluate(
                endpoint == null ? null : endpoint.getAssertions(),
                response.statusCode(), contentType, body, durationMs);
        boolean statusOk = response.statusCode() >= 200 && response.statusCode() < 400;
        boolean ok = statusOk && evaluator.passed(assertions);
        List<String> errors = new ArrayList<>();
        if (!statusOk) {
            errors.add("响应状态码为 " + response.statusCode());
        }
        for (ResponseAssertionEvaluator.AssertionResult assertion : assertions) {
            if (!assertion.passed()) {
                errors.add(assertion.name() + " 期望 " + assertion.expected()
                        + "，实际 " + assertion.actual());
            }
        }
        String message = ok ? "重放通过" : String.join("；", errors);
        return new ReplayResult(ok, record.status(), response.statusCode(), contentType, durationMs,
                truncate(body, 8000), assertions, message);
    }

    private EndpointDefinition findEndpoint(String endpointId) {
        if (endpointId == null || endpointId.isBlank()) {
            return null;
        }
        for (EndpointDefinition endpoint : registry.snapshot().endpoints()) {
            if (endpointId.equals(endpoint.getId())) {
                return endpoint;
            }
        }
        return null;
    }

    private String truncate(String value, int max) {
        return value != null && value.length() > max ? value.substring(0, max) + "…" : value;
    }

    public record ReplayResult(boolean ok,
                               int recordedStatus,
                               int status,
                               String contentType,
                               long durationMs,
                               String body,
                               List<ResponseAssertionEvaluator.AssertionResult> assertions,
                               String message) {
    }
}
