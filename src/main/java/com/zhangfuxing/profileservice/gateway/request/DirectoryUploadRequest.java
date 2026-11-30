package com.zhangfuxing.profileservice.gateway.request;

import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Locale;

/**
 * 目录共享的「原始字节流上传」请求判定。
 *
 * <p>页面上的上传走 {@code POST ?action=upload&filename=xxx}，请求体就是文件本身（非 multipart），
 * 由 {@code DirectoryRenderer} 直接把 {@code InputStream} 落到磁盘。这样大文件不会经过
 * multipart 解析、也不会被 {@code gateway.max-body-bytes} 挡掉，只受
 * {@code directory.max-upload-bytes} 约束。</p>
 *
 * <p>multipart 上传仍然保留给脚本/表单客户端，但那条路径依旧受 {@code gateway.max-body-bytes} 限制。</p>
 */
public final class DirectoryUploadRequest {

    /** 目标文件名（URL 编码放在 query 上）。 */
    public static final String FILENAME_PARAM = "filename";

    private DirectoryUploadRequest() {
    }

    /** 是否是目录响应的流式上传请求。 */
    public static boolean isStreaming(EndpointDefinition endpoint, HttpServletRequest request) {
        if (endpoint == null || request == null) {
            return false;
        }
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        ResponseDefinition response = endpoint.getResponse();
        DirectoryDefinition directory = response == null ? null : response.getDirectory();
        if (directory == null || !directory.isUpload()) {
            return false;
        }
        String contentType = request.getContentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) {
            return false;
        }
        String action = request.getParameter("action");
        return "upload".equalsIgnoreCase(action) && !filename(request).isBlank();
    }

    /** 目标文件名，未提供时返回空串。 */
    public static String filename(HttpServletRequest request) {
        String value = request.getParameter(FILENAME_PARAM);
        return value == null ? "" : value.trim();
    }
}
