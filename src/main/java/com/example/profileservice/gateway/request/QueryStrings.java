package com.example.profileservice.gateway.request;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 查询串解析。独立解析而不依赖 Servlet 参数 API，避免表单请求体与查询串混淆。
 * 同名参数取第一个值。
 */
public final class QueryStrings {

    private QueryStrings() {
    }

    public static Map<String, String> parse(String queryString) {
        Map<String, String> result = new LinkedHashMap<>();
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
            String name = decode(rawName);
            if (!result.containsKey(name)) {
                result.put(name, decode(rawValue));
            }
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
