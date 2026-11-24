package com.zhangfuxing.profileservice.gateway.render;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 生成 RFC 6266 / 5987 兼容的 Content-Disposition，中文文件名可被浏览器正确识别。
 */
public final class ContentDispositionBuilder {

    private ContentDispositionBuilder() {
    }

    public static String build(boolean attachment, String filename) {
        String mode = attachment ? "attachment" : "inline";
        if (filename == null || filename.isBlank()) {
            return mode;
        }
        String ascii = filename
                .replace("\\", "_")
                .replace("\"", "_")
                .replace("\r", "_")
                .replace("\n", "_");
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < ascii.length(); i++) {
            char c = ascii.charAt(i);
            safe.append(c >= 0x20 && c <= 0x7E ? c : '_');
        }
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
        return mode + "; filename=\"" + safe + "\"; filename*=UTF-8''" + encoded;
    }
}
