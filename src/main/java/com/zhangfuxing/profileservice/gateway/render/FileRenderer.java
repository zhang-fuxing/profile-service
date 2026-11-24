package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.FileDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 文件流响应：支持 classpath / 绝对路径 / 相对路径，支持中文文件名、附件下载与模板化文本文件。
 */
@Component
public class FileRenderer implements BodyRenderer {

    private final ApplicationContext applicationContext;

    private final PlaceholderResolver placeholderResolver;

    public FileRenderer(ApplicationContext applicationContext, PlaceholderResolver placeholderResolver) {
        this.applicationContext = applicationContext;
        this.placeholderResolver = placeholderResolver;
    }

    @Override
    public String type() {
        return "file";
    }

    @Override
    public String defaultContentType() {
        return "application/octet-stream";
    }

    @Override
    public boolean textual() {
        return false;
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        FileDefinition file = definition.getFile();
        if (file == null || file.getPath() == null || file.getPath().isBlank()) {
            throw new GatewayException(500, "INVALID_FILE_RESPONSE", "文件响应缺少 file.path");
        }
        String location = placeholderResolver.render(file.getPath(), context);
        Resource resource = resolve(location);
        if (!resource.exists() || !resource.isReadable()) {
            throw new GatewayException(404, "FILE_NOT_FOUND", "响应文件不存在: " + location);
        }

        String filename = file.getFilename() != null && !file.getFilename().isBlank()
                ? placeholderResolver.render(file.getFilename(), context)
                : resource.getFilename();
        String contentType = file.getContentType() != null && !file.getContentType().isBlank()
                ? placeholderResolver.render(file.getContentType(), context)
                : null;
        if (contentType != null) {
            response.setContentType(contentType);
        } else if (response.getContentType() == null
                || response.getContentType().startsWith("application/octet-stream")) {
            String guessed = ContentTypes.guess(filename);
            if (guessed != null) {
                response.setContentType(guessed);
            }
        }
        if (filename != null && !filename.isBlank()) {
            response.setHeader("Content-Disposition",
                    ContentDispositionBuilder.build(file.isAttachment(), filename));
        }

        if (file.isRenderTemplate()) {
            Charset charset = templateCharset(file.getEncoding());
            String template;
            try (InputStream inputStream = resource.getInputStream()) {
                template = new String(inputStream.readAllBytes(), charset);
            }
            byte[] bytes = placeholderResolver.render(template, context).getBytes(charset);
            response.setCharacterEncoding(charset.name());
            response.setContentLength(bytes.length);
            response.getOutputStream().write(bytes);
            return;
        }

        long length = resource.contentLength();
        if (length >= 0) {
            response.setContentLengthLong(length);
        }
        try (InputStream inputStream = resource.getInputStream()) {
            inputStream.transferTo(response.getOutputStream());
        }
    }

    private Charset templateCharset(String encoding) {
        if (encoding == null || encoding.isBlank()) {
            return java.nio.charset.StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding.trim());
        } catch (Exception ex) {
            throw new GatewayException(500, "INVALID_FILE_ENCODING", "不支持的文件编码: " + encoding);
        }
    }

    private Resource resolve(String location) {
        String value = location.trim();
        if (value.startsWith("classpath:") || value.startsWith("file:") || value.contains("://")) {
            return applicationContext.getResource(value);
        }
        Path path = Paths.get(value);
        return new FileSystemResource(path);
    }
}
