package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.support.GatewayAttributes;
import com.zhangfuxing.profileservice.gateway.web.BoundedResponseCapture;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 请求录制：内存环形缓冲，保留最近 N 条请求与响应，供管理台查看并生成回放配置。
 */
@Component
public class RequestRecorder {

    private static final Set<String> SENSITIVE_HEADERS = Set.of(
            "authorization", "cookie", "set-cookie", "x-admin-token", "proxy-authorization");

    private static final Set<String> IGNORED_HEADERS = Set.of(
            "host", "connection", "content-length", "accept-encoding", "user-agent",
            "accept", "content-type", "origin", "referer", "cache-control", "postman-token");

    private final GatewayProperties properties;

    private final RequestArchive archive;

    private final Deque<RequestRecord> records = new ArrayDeque<>();

    private final AtomicLong sequence = new AtomicLong();

    public RequestRecorder(GatewayProperties properties, RequestArchive archive) {
        this.properties = properties;
        this.archive = archive;
    }

    public boolean isEnabled() {
        return properties.getRecording().isEnabled();
    }

    public void record(HttpServletRequest request, HttpServletResponse response, BoundedResponseCapture capture) {
        if (!isEnabled()) {
            return;
        }
        String path = request.getRequestURI();
        if (path != null && path.startsWith(properties.getAdminPath())) {
            return;
        }
        long startNanos = attribute(request, GatewayAttributes.START_NANOS);
        long durationMs = startNanos == 0 ? 0 : (System.nanoTime() - startNanos) / 1_000_000;
        String body = requestBody(request);
        String responseBody = capture == null ? "" : capture.bodyText();
        if (!isTextual(response.getContentType())) {
            responseBody = "[binary " + captureSize(capture) + " bytes]";
        }
        responseBody = truncate(responseBody, properties.getRecording().effectiveMaxBodyChars());
        RequestRecord record = new RequestRecord(
                sequence.incrementAndGet(),
                Instant.now(),
                stringAttribute(request, GatewayAttributes.TRACE_ID),
                request.getMethod(),
                path == null ? "" : path,
                request.getQueryString() == null ? "" : request.getQueryString(),
                stringAttribute(request, GatewayAttributes.ENDPOINT_ID),
                response.getStatus(),
                durationMs,
                headers(request),
                body,
                responseBody,
                response.getContentType() == null ? "" : response.getContentType());
        synchronized (records) {
            records.addFirst(record);
            while (records.size() > Math.max(1, properties.getRecording().getMaxEntries())) {
                records.removeLast();
            }
        }
        archive.archive(record);
    }

    public List<RequestRecord> list(int limit, String filter) {
        List<RequestRecord> result = new ArrayList<>();
        String needle = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        synchronized (records) {
            for (RequestRecord record : records) {
                if (needle.isEmpty()
                        || record.path().toLowerCase(Locale.ROOT).contains(needle)
                        || record.endpointId().toLowerCase(Locale.ROOT).contains(needle)) {
                    result.add(record);
                    if (result.size() >= limit) {
                        break;
                    }
                }
            }
        }
        return result;
    }

    public RequestRecord find(long id) {
        synchronized (records) {
            for (RequestRecord record : records) {
                if (record.id() == id) {
                    return record;
                }
            }
        }
        return null;
    }

    public int size() {
        synchronized (records) {
            return records.size();
        }
    }

    public void clear() {
        synchronized (records) {
            records.clear();
        }
    }

    public boolean shouldRecordHeader(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return !IGNORED_HEADERS.contains(lower) && !SENSITIVE_HEADERS.contains(lower);
    }

    private Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> result = new LinkedHashMap<>();
        var names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            String name = names.nextElement();
            if (SENSITIVE_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                result.put(name, "[redacted]");
            } else if (shouldRecordHeader(name)) {
                result.put(name, request.getHeader(name));
            }
        }
        return result;
    }

    private String requestBody(HttpServletRequest request) {
        Object attribute = request.getAttribute(GatewayAttributes.REQUEST_BODY);
        if (attribute instanceof byte[] bytes) {
            return truncate(new String(bytes, StandardCharsets.UTF_8),
                    properties.getRecording().effectiveMaxBodyChars());
        }
        return "";
    }

    private boolean isTextual(String contentType) {
        if (contentType == null) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.startsWith("text/") || lower.contains("json") || lower.contains("xml")
                || lower.contains("javascript") || lower.contains("csv");
    }

    private int captureSize(BoundedResponseCapture capture) {
        return capture == null ? 0 : capture.capturedBytes();
    }

    private String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (maxChars <= 0) {
            return text;
        }
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "\n...[truncated]";
    }

    private long attribute(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        return value instanceof Long number ? number : 0;
    }

    private String stringAttribute(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        return value instanceof String text ? text : "";
    }

    /**
     * 一条录制记录。请求头中的敏感字段已脱敏。
     */
    public record RequestRecord(long id,
                                Instant at,
                                String traceId,
                                String method,
                                String path,
                                String query,
                                String endpointId,
                                int status,
                                long durationMs,
                                Map<String, String> requestHeaders,
                                String requestBody,
                                String responseBody,
                                String responseContentType) {

        public Map<String, String> headersView() {
            return Collections.unmodifiableMap(requestHeaders);
        }
    }
}

