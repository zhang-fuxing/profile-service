package com.zhangfuxing.profileservice.gateway.admin;

import com.zhangfuxing.profileservice.gateway.model.AssertionDefinition;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 对一次实际响应执行端点断言，返回逐项结果；空断言视为通过。
 */
@Component
public class ResponseAssertionEvaluator {

    public List<AssertionResult> evaluate(AssertionDefinition definition, int status,
                                          String contentType, String body, long durationMs) {
        List<AssertionResult> results = new ArrayList<>();
        if (definition == null || !definition.isConfigured()) {
            return results;
        }
        if (definition.getStatus() != null) {
            results.add(new AssertionResult("status", String.valueOf(definition.getStatus()),
                    String.valueOf(status), status == definition.getStatus()));
        }
        if (definition.getContentType() != null && !definition.getContentType().isBlank()) {
            String expected = normalizeContentType(definition.getContentType());
            String actual = normalizeContentType(contentType);
            results.add(new AssertionResult("content-type", expected, actual, expected.equals(actual)));
        }
        for (String expected : definition.bodyContains()) {
            boolean passed = body != null && body.contains(expected);
            results.add(new AssertionResult("body-contains", expected, passed ? "包含" : "未包含", passed));
        }
        for (String expected : definition.bodyNotContains()) {
            boolean passed = body == null || !body.contains(expected);
            results.add(new AssertionResult("body-not-contains", expected, passed ? "未包含" : "包含", passed));
        }
        if (definition.getMaxDurationMs() != null) {
            results.add(new AssertionResult("max-duration-ms",
                    String.valueOf(definition.getMaxDurationMs()), durationMs + " ms",
                    durationMs <= definition.getMaxDurationMs()));
        }
        return results;
    }

    public boolean passed(List<AssertionResult> results) {
        return results.stream().allMatch(AssertionResult::passed);
    }

    private String normalizeContentType(String value) {
        if (value == null) {
            return "";
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        int semicolon = normalized.indexOf(';');
        return semicolon < 0 ? normalized : normalized.substring(0, semicolon).trim();
    }

    public record AssertionResult(String name,
                                  String expected,
                                  String actual,
                                  boolean passed) {
    }
}
