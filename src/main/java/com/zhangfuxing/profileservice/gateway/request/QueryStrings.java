package com.zhangfuxing.profileservice.gateway.request;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 查询串解析。独立解析而不依赖 Servlet 参数 API，避免表单请求体与查询串混淆。
 * {@link #parse} 取同名参数的第一个值（兼容既有语义）；{@link #parseAll} 保留全部值。
 */
public final class QueryStrings {

    private QueryStrings() {
    }

    public static Map<String, String> parse(String queryString) {
        Map<String, String> result = new LinkedHashMap<>();
        parseAll(queryString).forEach((name, values) -> {
            if (!values.isEmpty()) {
                result.put(name, values.get(0));
            }
        });
        return result;
    }

    public static Map<String, List<String>> parseAll(String queryString) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (queryString == null || queryString.isEmpty()) {
            return result;
        }
        for (String pair : queryString.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int separator = pair.indexOf('=');
            String rawName = separator < 0 ? pair : pair.substring(0, separator);
            String rawValue = separator < 0 ? "" : pair.substring(separator + 1);
            result.computeIfAbsent(decode(rawName), key -> new ArrayList<>()).add(decode(rawValue));
        }
        return result;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return value;
        }
    }
}
