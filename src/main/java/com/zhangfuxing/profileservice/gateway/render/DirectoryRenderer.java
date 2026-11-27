package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Collator;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 目录共享响应：把文件系统目录挂到一个 HTTP 路径下。
 *
 * <p>访问目录返回 HTML 文件列表，访问文件按扩展名推断 Content-Type 后流式输出；
 * 文件默认附件下载，可通过 {@code ?download=false} 改为 inline 预览，
 * {@code ?download=zip} 可把当前目录打包下载。</p>
 *
 * <p>文件响应支持单段 Range、ETag/Last-Modified/304；安全边界为：只接受文件系统路径，
 * 相对路径会与根目录拼接后规范化，越界、绝对路径、以及指向根目录外的软链接一律返回 403。</p>
 */
@Component
public class DirectoryRenderer implements BodyRenderer {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final Range INVALID_RANGE = new Range(-1, -1);

    private final PlaceholderResolver placeholderResolver;

    private final TemplateEngine templateEngine;

    public DirectoryRenderer(PlaceholderResolver placeholderResolver, TemplateEngine templateEngine) {
        this.placeholderResolver = placeholderResolver;
        this.templateEngine = templateEngine;
    }

    @Override
    public String type() {
        return "directory";
    }

    @Override
    public String defaultContentType() {
        return "text/html";
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        DirectoryDefinition directory = definition.getDirectory();
        if (directory == null || directory.getPath() == null || directory.getPath().isBlank()) {
            throw new GatewayException(500, "INVALID_DIRECTORY_RESPONSE", "目录响应缺少 directory.path");
        }
        String location = placeholderResolver.render(directory.getPath(), context);
        Path root = resolveRoot(location);
        Path target = resolveTarget(root, relativePath(context));
        if (!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new GatewayException(404, "DIRECTORY_NOT_FOUND", "共享目录中不存在该路径");
        }
        Path real = toRealPath(target, root);
        if (!real.startsWith(root)) {
            throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止访问共享目录之外的路径");
        }
        rejectHiddenPath(root, real, directory);
        if (Files.isDirectory(real)) {
            renderDirectory(directory, definition, context, response, root, real);
            return;
        }
        if (Files.isRegularFile(real)) {
            renderFile(directory, definition, context, response, real, false);
            return;
        }
        throw new GatewayException(404, "DIRECTORY_NOT_FOUND", "该路径不是可访问的文件或目录");
    }

    private Path resolveRoot(String location) {
        String value = location == null ? "" : location.trim();
        if (value.isEmpty()) {
            throw new GatewayException(500, "INVALID_DIRECTORY_RESPONSE", "共享目录路径为空");
        }
        if (value.startsWith("classpath:")) {
            throw new GatewayException(500, "INVALID_DIRECTORY_ROOT",
                    "目录响应只支持文件系统路径，不支持 classpath: " + value);
        }
        if (value.contains("://") && !value.startsWith("file:")) {
            throw new GatewayException(500, "INVALID_DIRECTORY_ROOT", "目录响应只支持文件系统路径: " + value);
        }
        Path root;
        try {
            root = value.startsWith("file:")
                    ? filePrefixToPath(value)
                    : Paths.get(value);
        } catch (IllegalArgumentException ex) {
            throw new GatewayException(500, "INVALID_DIRECTORY_ROOT", "共享目录路径非法: " + value);
        }
        root = root.toAbsolutePath().normalize();
        if (!Files.exists(root)) {
            throw new GatewayException(500, "DIRECTORY_ROOT_NOT_FOUND", "共享目录不存在: " + value);
        }
        if (!Files.isDirectory(root)) {
            throw new GatewayException(500, "DIRECTORY_ROOT_NOT_DIRECTORY", "共享目录路径不是目录: " + value);
        }
        try {
            return root.toRealPath();
        } catch (IOException ex) {
            throw new GatewayException(500, "DIRECTORY_ROOT_NOT_READABLE",
                    "共享目录不可读: " + value, ex);
        }
    }

    private Path filePrefixToPath(String value) {
        String tail = value.substring("file:".length());
        if (tail.startsWith("//")) {
            return Paths.get(URI.create(value));
        }
        return Paths.get(tail);
    }

    private String relativePath(GatewayRequestContext context) {
        return wildcardTail(context);
    }

    /**
     * 路由使用 {@code /**} 时 AntPathMatcher 不会生成路径变量，这里按通配符所在的
     * 路径段位置截取剩余路径。
     */
    private String wildcardTail(GatewayRequestContext context) {
        String[] patternSegments = context.endpoint().getPath().split("/", -1);
        int wildcardAt = -1;
        for (int i = 0; i < patternSegments.length; i++) {
            String segment = patternSegments[i];
            if ("**".equals(segment)) {
                wildcardAt = i;
                break;
            }
        }
        if (wildcardAt < 0) {
            return "";
        }
        String[] requestSegments = requestPath(context.request()).split("/", -1);
        if (requestSegments.length <= wildcardAt) {
            return "";
        }
        StringBuilder relative = new StringBuilder();
        for (int i = wildcardAt; i < requestSegments.length; i++) {
            if (requestSegments[i].isEmpty()) {
                continue;
            }
            if (relative.length() > 0) {
                relative.append('/');
            }
            relative.append(requestSegments[i]);
        }
        try {
            return UriUtils.decode(relative.toString(), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return relative.toString();
        }
    }

    private Path resolveTarget(Path root, String relative) {
        String value = relative == null ? "" : relative.trim();
        while (value.startsWith("/") || value.startsWith("\\")) {
            value = value.substring(1);
        }
        if (value.indexOf('\0') >= 0) {
            throw new GatewayException(400, "INVALID_DIRECTORY_PATH", "路径包含非法字符");
        }
        Path relativePath;
        try {
            relativePath = Paths.get(value);
        } catch (InvalidPathException ex) {
            throw new GatewayException(400, "INVALID_DIRECTORY_PATH", "路径非法: " + value);
        }
        if (relativePath.isAbsolute()) {
            throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止使用绝对路径访问共享目录");
        }
        Path target = root.resolve(relativePath).normalize();
        if (!target.startsWith(root)) {
            throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止访问共享目录之外的路径");
        }
        return target;
    }

    private Path toRealPath(Path target, Path root) {
        try {
            Path real = target.toRealPath();
            if (!real.startsWith(root)) {
                throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止访问共享目录之外的路径");
            }
            return real;
        } catch (NoSuchFileException ex) {
            throw new GatewayException(404, "DIRECTORY_NOT_FOUND", "共享目录中不存在该路径");
        } catch (AccessDeniedException ex) {
            throw new GatewayException(403, "DIRECTORY_FORBIDDEN", "没有权限访问该路径");
        } catch (IOException ex) {
            throw new GatewayException(404, "DIRECTORY_NOT_FOUND", "共享目录中不存在该路径");
        }
    }

    private void rejectHiddenPath(Path root, Path real, DirectoryDefinition directory) {
        if (directory.isShowHidden() || real.equals(root)) {
            return;
        }
        for (Path part : root.relativize(real)) {
            if (part.toString().startsWith(".")) {
                throw new GatewayException(403, "DIRECTORY_HIDDEN", "该路径在共享目录中不可见");
            }
        }
    }

    private void renderDirectory(DirectoryDefinition directory,
                                 ResponseDefinition definition,
                                 GatewayRequestContext context,
                                 HttpServletResponse response,
                                 Path root,
                                 Path real) throws IOException {
        String path = requestPath(context.request());
        if (!path.endsWith("/")) {
            String location = context.request().getContextPath() + path + "/";
            String query = context.request().getQueryString();
            if (query != null && !query.isBlank()) {
                location = location + "?" + query;
            }
            response.setStatus(302);
            response.setHeader(HttpHeaders.LOCATION, location);
            return;
        }
        if (isZipRequest(context)) {
            renderZip(directory, context, response, root, real);
            return;
        }

        Path index = resolveIndex(directory, root, real);
        if (index != null) {
            renderFile(directory, definition, context, response, index, true);
            return;
        }
        if (!directory.isListing()) {
            throw new GatewayException(403, "DIRECTORY_LISTING_DISABLED", "该共享目录已关闭目录浏览");
        }
        renderListing(directory, definition, context, response, root, real, path);
    }

    private boolean isZipRequest(GatewayRequestContext context) {
        String value = context.query().get("download");
        return value != null && ("zip".equals(value.trim().toLowerCase(Locale.ROOT))
                || "archive".equals(value.trim().toLowerCase(Locale.ROOT)));
    }

    private Path resolveIndex(DirectoryDefinition directory, Path root, Path real) {
        String indexFile = directory.getIndexFile();
        if (indexFile == null || indexFile.isBlank()) {
            return null;
        }
        Path index;
        try {
            index = real.resolve(indexFile.trim()).normalize();
        } catch (InvalidPathException ex) {
            return null;
        }
        if (!index.startsWith(root) || !Files.isRegularFile(index)) {
            return null;
        }
        try {
            Path indexReal = index.toRealPath();
            if (!indexReal.startsWith(root)) {
                throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止访问共享目录之外的路径");
            }
            rejectHiddenPath(root, indexReal, directory);
            return indexReal;
        } catch (NoSuchFileException ex) {
            return null;
        } catch (IOException ex) {
            return null;
        }
    }

    private void renderListing(DirectoryDefinition directory,
                               ResponseDefinition definition,
                               GatewayRequestContext context,
                               HttpServletResponse response,
                               Path root,
                               Path real,
                               String path) throws IOException {
        Charset charset = charset(definition);
        String displayPath = displayPath(root, real);
        int depth = displayPath.isEmpty() ? 0 : displayPath.split("/").length;
        Listing listing = listEntries(directory, root, real);
        List<Map<String, Object>> entries = listing.entries();
        boolean truncated = listing.truncated();

        long fileCount = entries.stream().filter(entry -> !(Boolean) entry.get("directory")).count();
        long totalSize = entries.stream()
                .filter(entry -> !(Boolean) entry.get("directory"))
                .mapToLong(entry -> (Long) entry.get("sizeValue"))
                .sum();

        Context templateContext = new Context(Locale.SIMPLIFIED_CHINESE);
        templateContext.setVariable("pageTitle", "共享目录 · " + context.endpoint().getId());
        templateContext.setVariable("endpointId", context.endpoint().getId());
        templateContext.setVariable("displayPath", displayPath.isEmpty() ? "/" : "/" + displayPath);
        templateContext.setVariable("breadcrumbs", breadcrumbs(displayPath, depth));
        templateContext.setVariable("parentHref", depth == 0 ? null : "../");
        templateContext.setVariable("entries", entries);
        templateContext.setVariable("fileCount", fileCount);
        templateContext.setVariable("totalSize", formatSize(totalSize));
        templateContext.setVariable("truncated", truncated);
        templateContext.setVariable("maxEntries", directory.getMaxEntries());
        templateContext.setVariable("generatedAt", LocalDateTime.now().format(TIME_FORMAT));
        templateContext.setVariable("zipEnabled", directory.isZip());
        templateContext.setVariable("zipHref", path + "?download=zip");

        String html = templateEngine.process("gateway/directory", templateContext);
        byte[] bytes = html.getBytes(charset);
        response.setContentType("text/html;charset=" + charset.name());
        response.setCharacterEncoding(charset.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'");
        response.setContentLength(bytes.length);
        if (!isHead(context.request())) {
            response.getOutputStream().write(bytes);
        }
    }

    private void renderZip(DirectoryDefinition directory,
                           GatewayRequestContext context,
                           HttpServletResponse response,
                           Path root,
                           Path real) throws IOException {
        if (!directory.isZip()) {
            throw new GatewayException(403, "DIRECTORY_ZIP_DISABLED", "该共享目录未开启 ZIP 打包下载");
        }
        List<Path> files = new ArrayList<>();
        collectZipFiles(directory, root, real, files);
        long totalBytes = 0;
        for (Path file : files) {
            try {
                totalBytes += Files.size(file);
            } catch (IOException ignored) {
                // 读不到大小的文件仍可放进 zip，大小只用于上限判断
            }
            if (directory.getMaxZipBytes() > 0 && totalBytes > directory.getMaxZipBytes()) {
                throw new GatewayException(413, "DIRECTORY_ZIP_TOO_LARGE",
                        "ZIP 内容超过上限 " + formatSize(directory.getMaxZipBytes()));
            }
            if (files.size() > Math.max(1, directory.getMaxEntries())) {
                throw new GatewayException(413, "DIRECTORY_ZIP_TOO_MANY_FILES",
                        "ZIP 文件数量超过上限 " + directory.getMaxEntries());
            }
        }

        String dirName = real.getFileName() == null ? "shared" : real.getFileName().toString();
        String filename = dirName + ".zip";
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition",
                ContentDispositionBuilder.build(true, filename));
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        if (isHead(context.request())) {
            return;
        }
        try (ZipOutputStream zip = new ZipOutputStream(response.getOutputStream(), StandardCharsets.UTF_8)) {
            for (Path file : files) {
                String entryName = real.relativize(file).toString().replace('\\', '/');
                zip.putNextEntry(new ZipEntry(entryName));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
    }

    private void collectZipFiles(DirectoryDefinition directory,
                                 Path root,
                                 Path current,
                                 List<Path> files) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(current)) {
            for (Path child : stream) {
                String name = child.getFileName().toString();
                if (!directory.isShowHidden() && isHidden(child, name)) {
                    continue;
                }
                Path childReal;
                try {
                    childReal = child.toRealPath();
                } catch (IOException ex) {
                    continue;
                }
                if (!childReal.startsWith(root) || !Files.isReadable(childReal)) {
                    continue;
                }
                if (Files.isDirectory(childReal)) {
                    collectZipFiles(directory, root, childReal, files);
                } else if (Files.isRegularFile(childReal)) {
                    if (files.size() >= Math.max(1, directory.getMaxEntries())) {
                        throw new GatewayException(413, "DIRECTORY_ZIP_TOO_MANY_FILES",
                                "ZIP 文件数量超过上限 " + directory.getMaxEntries());
                    }
                    files.add(childReal);
                }
            }
        } catch (AccessDeniedException ex) {
            throw new GatewayException(403, "DIRECTORY_FORBIDDEN", "没有权限读取该目录");
        }
    }

    private void renderFile(DirectoryDefinition directory,
                            ResponseDefinition definition,
                            GatewayRequestContext context,
                            HttpServletResponse response,
                            Path real,
                            boolean indexMode) throws IOException {
        long length = Files.size(real);
        if (directory.getMaxFileBytes() > 0 && length > directory.getMaxFileBytes()) {
            throw new GatewayException(413, "DIRECTORY_FILE_TOO_LARGE",
                    "文件超过下载上限 " + formatSize(directory.getMaxFileBytes()));
        }
        long lastModified = Files.getLastModifiedTime(real).toMillis();
        String etag = etag(length, lastModified);
        response.setHeader(HttpHeaders.ETAG, etag);
        response.setDateHeader(HttpHeaders.LAST_MODIFIED, lastModified);
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");

        String ifNoneMatch = context.request().getHeader(HttpHeaders.IF_NONE_MATCH);
        if (ifNoneMatch != null && etagMatches(ifNoneMatch, etag)) {
            response.setStatus(304);
            return;
        }
        String ifModifiedSince = context.request().getHeader(HttpHeaders.IF_MODIFIED_SINCE);
        if (ifNoneMatch == null && ifModifiedSince != null
                && notModifiedSince(ifModifiedSince, lastModified)) {
            response.setStatus(304);
            return;
        }

        String rangeHeader = context.request().getHeader(HttpHeaders.RANGE);
        String ifRange = context.request().getHeader(HttpHeaders.IF_RANGE);
        if (rangeHeader != null && ifRange != null && !ifRangeMatches(ifRange, etag, lastModified)) {
            rangeHeader = null;
        }
        Range range = rangeHeader == null ? null : parseRange(rangeHeader, length);
        if (range == INVALID_RANGE) {
            throw new GatewayException(416, "RANGE_NOT_SATISFIABLE", "请求的文件范围不可满足",
                    Map.of(HttpHeaders.CONTENT_RANGE, "bytes */" + length));
        }

        String filename = real.getFileName().toString();
        String contentType = ContentTypes.guess(filename);
        if (contentType == null) {
            contentType = "application/octet-stream";
        }
        if (isTextual(contentType)) {
            contentType = contentType + ";charset=" + charset(definition).name();
        }
        response.setContentType(contentType);
        boolean attachment = isAttachment(directory, context, indexMode ? false : directory.isDownload());
        response.setHeader("Content-Disposition", ContentDispositionBuilder.build(attachment, filename));
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, must-revalidate");

        if (range != null) {
            response.setStatus(206);
            response.setHeader(HttpHeaders.CONTENT_RANGE,
                    "bytes " + range.start() + "-" + range.end() + "/" + length);
            response.setContentLengthLong(range.length());
        } else {
            response.setContentLengthLong(length);
        }
        if (isHead(context.request())) {
            return;
        }
        if (range != null) {
            writeRange(real, response, range.start(), range.length());
        } else {
            try (InputStream inputStream = Files.newInputStream(real)) {
                inputStream.transferTo(response.getOutputStream());
            }
        }
    }

    private void writeRange(Path file, HttpServletResponse response, long start, long length)
            throws IOException {
        try (InputStream inputStream = Files.newInputStream(file)) {
            inputStream.skipNBytes(start);
            byte[] buffer = new byte[8192];
            long remaining = length;
            while (remaining > 0) {
                int read = inputStream.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    break;
                }
                response.getOutputStream().write(buffer, 0, read);
                remaining -= read;
            }
        }
    }

    private String etag(long length, long lastModified) {
        return "\"" + Long.toHexString(length) + "-" + Long.toHexString(lastModified) + "\"";
    }

    private boolean etagMatches(String header, String etag) {
        for (String part : header.split(",")) {
            String value = part.trim();
            if ("*".equals(value)) {
                return true;
            }
            if (value.startsWith("W/")) {
                value = value.substring(2);
            }
            if (value.equals(etag)) {
                return true;
            }
        }
        return false;
    }

    private boolean notModifiedSince(String header, long lastModified) {
        try {
            Instant instant = ZonedDateTime.parse(header.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant();
            return lastModified / 1000 <= instant.getEpochSecond();
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean ifRangeMatches(String value, String etag, long lastModified) {
        String trimmed = value.trim();
        if (trimmed.startsWith("\"") || trimmed.startsWith("W/")) {
            return etagMatches(trimmed, etag);
        }
        return notModifiedSince(trimmed, lastModified);
    }

    /**
     * 只支持单段 Range；多段 Range 返回 416，避免一次性占用大量内存拼 multipart/byteranges。
     */
    private Range parseRange(String header, long length) {
        String value = header.trim();
        if (!value.toLowerCase(Locale.ROOT).startsWith("bytes=") || value.contains(",") || length <= 0) {
            return INVALID_RANGE;
        }
        String spec = value.substring("bytes=".length()).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return INVALID_RANGE;
        }
        String startText = spec.substring(0, dash).trim();
        String endText = spec.substring(dash + 1).trim();
        try {
            if (startText.isEmpty()) {
                long suffix = Long.parseLong(endText);
                if (suffix <= 0) {
                    return INVALID_RANGE;
                }
                long start = Math.max(0, length - suffix);
                return new Range(start, length - 1);
            }
            long start = Long.parseLong(startText);
            if (start < 0 || start >= length) {
                return INVALID_RANGE;
            }
            long end = endText.isEmpty() ? length - 1 : Long.parseLong(endText);
            if (end < start) {
                return INVALID_RANGE;
            }
            end = Math.min(end, length - 1);
            return new Range(start, end);
        } catch (NumberFormatException ex) {
            return INVALID_RANGE;
        }
    }

    private Listing listEntries(DirectoryDefinition directory, Path root, Path directoryPath)
            throws IOException {
        int max = Math.max(1, directory.getMaxEntries());
        List<Map<String, Object>> entries = new ArrayList<>();
        boolean truncated = false;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directoryPath)) {
            for (Path child : stream) {
                String name = child.getFileName().toString();
                if (!directory.isShowHidden() && isHidden(child, name)) {
                    continue;
                }
                Path childReal;
                try {
                    childReal = child.toRealPath();
                } catch (IOException ex) {
                    continue;
                }
                if (!childReal.startsWith(root) || !Files.isReadable(childReal)) {
                    continue;
                }
                boolean childDirectory = Files.isDirectory(childReal);
                if (entries.size() >= max) {
                    truncated = true;
                    break;
                }
                entries.add(entry(name, childReal, childDirectory));
            }
        } catch (AccessDeniedException ex) {
            throw new GatewayException(403, "DIRECTORY_FORBIDDEN", "没有权限读取该目录");
        }
        entries.sort(entryComparator());
        return new Listing(entries, truncated);
    }

    private Map<String, Object> entry(String name, Path real, boolean directory) {
        String href = UriUtils.encodePathSegment(name, StandardCharsets.UTF_8) + (directory ? "/" : "");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", name);
        entry.put("directory", directory);
        entry.put("href", href);
        entry.put("icon", icon(name, directory));
        entry.put("kind", directory ? "文件夹" : "文件");
        long size = 0;
        if (!directory) {
            try {
                size = Files.size(real);
            } catch (IOException ignored) {
                size = 0;
            }
        }
        entry.put("sizeValue", size);
        entry.put("size", directory ? "—" : formatSize(size));
        entry.put("modified", modified(real));
        if (!directory) {
            entry.put("viewHref", href + "?download=false");
            entry.put("downloadHref", href + "?download=true");
        }
        return entry;
    }

    private Comparator<Map<String, Object>> entryComparator() {
        Collator collator = Collator.getInstance(Locale.CHINA);
        collator.setStrength(Collator.PRIMARY);
        return (left, right) -> {
            boolean leftDirectory = (Boolean) left.get("directory");
            boolean rightDirectory = (Boolean) right.get("directory");
            if (leftDirectory != rightDirectory) {
                return leftDirectory ? -1 : 1;
            }
            return collator.compare((String) left.get("name"), (String) right.get("name"));
        };
    }

    private List<Map<String, Object>> breadcrumbs(String displayPath, int depth) {
        List<Map<String, Object>> crumbs = new ArrayList<>();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("name", "根目录");
        root.put("href", depth == 0 ? null : "../".repeat(depth));
        crumbs.add(root);
        if (depth == 0) {
            return crumbs;
        }
        String[] parts = displayPath.split("/");
        for (int i = 0; i < parts.length; i++) {
            Map<String, Object> crumb = new LinkedHashMap<>();
            crumb.put("name", parts[i]);
            crumb.put("href", i == parts.length - 1 ? null : "../".repeat(parts.length - 1 - i));
            crumbs.add(crumb);
        }
        return crumbs;
    }

    private boolean isAttachment(DirectoryDefinition directory, GatewayRequestContext context,
                                 boolean defaultAttachment) {
        String value = context.query().get("download");
        if (value != null) {
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            if (normalized.equals("false") || normalized.equals("0")
                    || normalized.equals("no") || normalized.equals("off")) {
                return false;
            }
            if (normalized.equals("true") || normalized.equals("1")
                    || normalized.equals("yes") || normalized.equals("on")) {
                return true;
            }
        }
        return defaultAttachment;
    }

    private boolean isHidden(Path path, String name) {
        if (name.startsWith(".")) {
            return true;
        }
        try {
            return Files.isHidden(path);
        } catch (IOException ex) {
            return false;
        }
    }

    private String modified(Path path) {
        try {
            Instant instant = Files.getLastModifiedTime(path).toInstant();
            return LocalDateTime.ofInstant(instant, ZoneId.systemDefault()).format(TIME_FORMAT);
        } catch (IOException ex) {
            return "—";
        }
    }

    private String icon(String name, boolean directory) {
        if (directory) {
            return "📁";
        }
        String extension = extension(name);
        return switch (extension) {
            case "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico", "tif", "tiff" -> "🖼️";
            case "mp4", "mov", "webm", "mkv", "avi", "mp3", "wav", "ogg", "flac", "m4a" -> "🎬";
            case "pdf" -> "📕";
            case "zip", "gz", "7z", "rar", "tar" -> "🗜️";
            case "json", "xml", "yml", "yaml", "sql", "java", "js", "ts", "html", "css" -> "🧩";
            case "xls", "xlsx", "csv" -> "📊";
            case "doc", "docx" -> "📝";
            case "ppt", "pptx" -> "📽️";
            default -> "📄";
        };
    }

    private String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1
                ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        for (String unit : units) {
            value /= 1024;
            if (value < 1024) {
                return String.format(Locale.ROOT, "%.1f %s", value, unit);
            }
        }
        return String.format(Locale.ROOT, "%.1f PB", value / 1024);
    }

    private String displayPath(Path root, Path real) {
        return root.relativize(real).toString().replace('\\', '/');
    }

    private Charset charset(ResponseDefinition definition) {
        String name = definition.getCharset();
        if (name == null || name.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(name.trim());
        } catch (Exception ex) {
            return StandardCharsets.UTF_8;
        }
    }

    private boolean isTextual(String contentType) {
        String value = contentType.toLowerCase(Locale.ROOT);
        return value.startsWith("text/")
                || value.contains("json")
                || value.contains("xml")
                || value.contains("javascript")
                || value.contains("yaml")
                || value.contains("sql");
    }

    private boolean isHead(HttpServletRequest request) {
        return "HEAD".equalsIgnoreCase(request.getMethod());
    }

    private String requestPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        return uri.isEmpty() ? "/" : uri;
    }

    private record Range(long start, long end) {
        long length() {
            return end - start + 1;
        }
    }

    private record Listing(List<Map<String, Object>> entries, boolean truncated) {
    }
}
