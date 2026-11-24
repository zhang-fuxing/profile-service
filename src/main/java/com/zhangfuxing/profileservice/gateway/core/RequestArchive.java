package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.support.ReplayConfigGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 录制落盘：把每条请求以单行 JSON 追加到 {@code recording.persist-dir} 下，
 * 文件名按天滚动（{@code requests-YYYY-MM-DD.jsonl}），一行一条、便于 grep 与后续导入。
 *
 * <p>写入发生在请求线程内，保证请求返回时文件已可见；体量大或高并发场景请只在对账/联调环境开启。
 * 写盘失败只记录 WARN，不影响业务响应。</p>
 */
@Component
public class RequestArchive {

    private static final Logger log = LoggerFactory.getLogger(RequestArchive.class);

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final GatewayProperties properties;

    private final ObjectMapper objectMapper;

    private final Object lock = new Object();

    private final AtomicLong archived = new AtomicLong();

    public RequestArchive(GatewayProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return properties.getRecording().isEnabled() && properties.getRecording().isPersistEnabled();
    }

    public Path directory() {
        return Path.of(properties.getRecording().getPersistDir()).toAbsolutePath().normalize();
    }

    public long archivedCount() {
        return archived.get();
    }

    /**
     * 追加一条记录；{@code replayYaml} 一并写入，方便直接把落盘内容变成接口配置。
     */
    public void archive(RequestRecorder.RequestRecord record) {
        if (!isEnabled()) {
            return;
        }
        Path dir = directory();
        Path file = dir.resolve("requests-" + DAY.format(record.at().atZone(ZoneId.systemDefault())) + ".jsonl");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", record.id());
        payload.put("at", record.at().toString());
        payload.put("traceId", record.traceId());
        payload.put("method", record.method());
        payload.put("path", record.path());
        payload.put("query", record.query());
        payload.put("endpointId", record.endpointId());
        payload.put("status", record.status());
        payload.put("durationMs", record.durationMs());
        payload.put("requestHeaders", record.requestHeaders());
        payload.put("requestBody", record.requestBody());
        payload.put("responseContentType", record.responseContentType());
        payload.put("responseBody", record.responseBody());
        payload.put("replayYaml", ReplayConfigGenerator.generate(record));
        try {
            String line = objectMapper.writeValueAsString(payload) + System.lineSeparator();
            synchronized (lock) {
                Files.createDirectories(dir);
                Files.writeString(file, line, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            archived.incrementAndGet();
        } catch (IOException | RuntimeException ex) {
            log.warn("录制落盘失败，file={}, reason={}", file, ex.toString());
        }
    }
}

