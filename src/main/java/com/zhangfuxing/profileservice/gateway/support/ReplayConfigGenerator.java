package com.zhangfuxing.profileservice.gateway.support;

import com.zhangfuxing.profileservice.gateway.core.RequestRecorder.RequestRecord;
import com.zhangfuxing.profileservice.gateway.request.QueryStrings;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 把一条录制记录转成可直接落盘的 endpoint YAML，用于快速回放真实请求。
 */
public final class ReplayConfigGenerator {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final List<String> SKIP_HEADER_PARAMS = List.of(
            "content-length", "transfer-encoding", "x-trace-id", "x-request-id");

    private ReplayConfigGenerator() {
    }

    public static String generate(RequestRecord record) {
        String id = "replay-" + record.id();
        StringBuilder yaml = new StringBuilder();
        yaml.append("endpoints:\n");
        yaml.append("  - id: ").append(id).append('\n');
        yaml.append("    path: ").append(record.path()).append('\n');
        yaml.append("    methods: [").append(record.method()).append("]\n");
        yaml.append("    description: \"").append("录制于 ")
                .append(TIME.format(record.at().atZone(ZoneId.systemDefault())))
                .append("\"\n");
        yaml.append("    tags: [replay]\n");

        Map<String, String> query = QueryStrings.parse(record.query());
        StringBuilder params = new StringBuilder();
        for (String name : query.keySet()) {
            params.append("        - name: ").append(name).append('\n');
            params.append("          in: QUERY\n");
            params.append("          required: false\n");
        }
        for (String name : record.requestHeaders().keySet()) {
            if (SKIP_HEADER_PARAMS.contains(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            params.append("        - name: ").append(name).append('\n');
            params.append("          in: HEADER\n");
            params.append("          required: false\n");
        }
        if (!params.isEmpty()) {
            yaml.append("    request:\n");
            yaml.append("      params:\n").append(params);
        }

        yaml.append("    response:\n");
        yaml.append("      status: ").append(record.status()).append('\n');
        String body = record.responseBody() == null ? "" : record.responseBody().stripTrailing();
        if (body.isEmpty()) {
            yaml.append("      type: empty\n");
        } else {
            yaml.append("      type: ").append(typeOf(record.responseContentType(), body)).append('\n');
            yaml.append("      body: |\n");
            for (String line : body.split("\\R", -1)) {
                yaml.append("        ").append(line).append('\n');
            }
        }
        return yaml.toString();
    }

    private static String typeOf(String contentType, String body) {
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        String trimmed = body.stripLeading();
        if (type.contains("json") && (trimmed.startsWith("{") || trimmed.startsWith("["))) {
            return "json";
        }
        if (type.contains("xml") && trimmed.startsWith("<")) {
            return "xml";
        }
        return "text";
    }
}
