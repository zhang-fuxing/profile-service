package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.bridge.TransferDirectoryBridge;
import com.zhangfuxing.profileservice.gateway.model.DirectoryAuthDefinition;
import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.DirectoryUploadRequest;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.request.UploadedFile;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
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
import java.util.Set;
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
 *
 * <p>可选的写操作（POST）：{@code action=upload} 接收 multipart 文件写入当前目录，
 * {@code action=mkdir} 新建子目录，{@code action=login}/{@code action=logout} 处理目录登录会话。
 * 配置 {@code directory.auth} 后，浏览、下载与写操作都要求有效会话；密码由浏览器 RSA 加密后提交。</p>
 */
@Component
public class DirectoryRenderer implements BodyRenderer {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final Range INVALID_RANGE = new Range(-1, -1);

    static final String ACTION_LOGIN = "login";

    static final String ACTION_LOGOUT = "logout";

    static final String ACTION_UPLOAD = "upload";

    static final String ACTION_MKDIR = "mkdir";

    private static final Set<String> WINDOWS_RESERVED = Set.of(
            "con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    /** 一次 mkdir 请求最多创建的层级数，避免一个请求铺开过深的目录树。 */
    private static final int MAX_DIRECTORY_DEPTH = 32;

    private final PlaceholderResolver placeholderResolver;

    private final TemplateEngine templateEngine;

    private final DirectoryAuthService authService;

    /**
     * 传输模块桥。transfer 关闭时为空，目录行为与融合前一致。
     *
     * <p>这里是可选依赖，不能用构造参数直接注入 {@code TransferDirectoryBridge}：
     * 该 Bean 只在 {@code modules.transfer.enabled=true} 时存在。</p>
     */
    private final ObjectProvider<TransferDirectoryBridge> transferBridge;

    public DirectoryRenderer(PlaceholderResolver placeholderResolver,
                             TemplateEngine templateEngine,
                             DirectoryAuthService authService,
                             ObjectProvider<TransferDirectoryBridge> transferBridge) {
        this.placeholderResolver = placeholderResolver;
        this.templateEngine = templateEngine;
        this.authService = authService;
        this.transferBridge = transferBridge;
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
        boolean post = isPost(context.request());
        String action = action(context);

        if (post && ACTION_LOGIN.equals(action)) {
            handleLogin(directory, context, response);
            return;
        }
        if (post && ACTION_LOGOUT.equals(action)) {
            handleLogout(context, response);
            return;
        }

        // 认证先于路径解析，避免未登录时通过 404/403 探测目录内是否存在某个路径。
        if (directory.isAuthConfigured() && !isAuthenticated(directory, context)) {
            if (post) {
                throw new GatewayException(401, "DIRECTORY_UNAUTHORIZED", "该共享目录需要登录后操作");
            }
            renderLogin(context, response, null, 200);
            return;
        }

        Path target = resolveTarget(root, relativePath(context));
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new GatewayException(404, "DIRECTORY_NOT_FOUND", "共享目录中不存在该路径");
        }
        Path real = toRealPath(target, root);
        if (!real.startsWith(root)) {
            throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止访问共享目录之外的路径");
        }
        rejectHiddenPath(root, real, directory);

        if (post) {
            handleWrite(directory, context, response, root, real);
            return;
        }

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

    private boolean isPost(HttpServletRequest request) {
        return "POST".equalsIgnoreCase(request.getMethod());
    }

    private boolean isAuthenticated(DirectoryDefinition directory, GatewayRequestContext context) {
        return authService.sessionUser(context.request(), context.endpoint().getId(), directory.getAuth()) != null;
    }

    /**
     * 写操作与登录通过表单字段 action 区分，兼容 query 传参；multipart 未声明 action 时按上传处理。
     *
     * <p>先看 query：分片上传把 {@code action=chunk} 放在 query 上、请求体是裸字节，
     * 若先去读 form 会把请求体当表单解析掉，后面的存储层只能读到 0 字节。</p>
     */
    private String action(GatewayRequestContext context) {
        String value = context.query().get("action");
        if (value == null || value.isBlank()) {
            value = context.form().get("action");
        }
        if (value == null || value.isBlank()) {
            String contentType = context.request().getContentType();
            if (contentType != null
                    && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/form-data")) {
                return ACTION_UPLOAD;
            }
            return "";
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 目录登录：只接受 RSA 加密后的密码（字段 password + password-algorithm），
     * 明文密码一律拒绝，避免密码出现在网络与访问日志中。
     */
    private void handleLogin(DirectoryDefinition directory,
                             GatewayRequestContext context,
                             HttpServletResponse response) throws IOException {
        DirectoryAuthDefinition auth = directory.getAuth();
        if (auth == null || !auth.isConfigured()) {
            throw new GatewayException(400, "DIRECTORY_AUTH_NOT_REQUIRED",
                    "该共享目录未配置访问凭据，无需登录");
        }
        String algorithm = context.form().get("password-algorithm");
        if (algorithm == null
                || !DirectoryAuthService.PASSWORD_ALGORITHM.equals(algorithm.trim().toLowerCase(Locale.ROOT))) {
            throw new GatewayException(400, "DIRECTORY_PASSWORD_NOT_ENCRYPTED",
                    "密码必须使用前端 RSA 加密提交，请刷新登录页后重试");
        }
        String username = context.form().get("username");
        username = username == null ? "" : username.trim();
        String password = authService.decryptPassword(context.form().get("password"));
        if (!authService.credentialsMatch(auth, username, password)) {
            sleepQuietly();
            renderLogin(context, response, "用户名或密码不正确", 401);
            return;
        }
        authService.writeSessionCookie(response, context.request(), context.endpoint().getId(),
                username, auth, context.endpoint().getPath());
        redirect(response, currentUrl(context));
    }

    private void handleLogout(GatewayRequestContext context,
                              HttpServletResponse response) {
        authService.clearSessionCookie(response, context.request(), context.endpoint().getId(),
                context.endpoint().getPath());
        redirect(response, directoryUrl(context));
    }

    private void renderLogin(GatewayRequestContext context,
                             HttpServletResponse response,
                             String errorMessage,
                             int status) throws IOException {
        String contextPath = context.request().getContextPath();
        Context templateContext = new Context(Locale.SIMPLIFIED_CHINESE);
        templateContext.setVariable("pageTitle", "需要登录 · " + context.endpoint().getId());
        templateContext.setVariable("endpointId", context.endpoint().getId());
        templateContext.setVariable("targetPath", requestPath(context.request()));
        templateContext.setVariable("actionUrl", currentUrl(context));
        templateContext.setVariable("publicKey", authService.publicKeyBase64());
        templateContext.setVariable("passwordAlgorithm", DirectoryAuthService.PASSWORD_ALGORITHM);
        templateContext.setVariable("errorMessage", errorMessage);
        templateContext.setVariable("contextPath", contextPath);
        templateContext.setVariable("scriptSrc", contextPath + "/gateway/directory-login.js");
        templateContext.setVariable("vendorScriptSrc", contextPath + "/gateway/vendor/forge.min.js");

        String html = templateEngine.process("gateway/directory-login", templateContext);
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setContentType("text/html;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Content-Security-Policy", pageCsp());
        response.setContentLength(bytes.length);
        if (!isHead(context.request())) {
            response.getOutputStream().write(bytes);
        }
    }

    private void handleWrite(DirectoryDefinition directory,
                             GatewayRequestContext context,
                             HttpServletResponse response,
                             Path root,
                             Path real) throws IOException {
        if (!Files.isDirectory(real)) {
            throw new GatewayException(400, "DIRECTORY_NOT_DIRECTORY", "只能在目录内上传文件或新建子目录");
        }
        String action = action(context);
        switch (action) {
            case ACTION_UPLOAD -> uploadFiles(directory, context, root, real);
            case ACTION_MKDIR -> createDirectory(directory, context, root, real);
            default -> throw new GatewayException(400, "DIRECTORY_ACTION_UNSUPPORTED",
                    "未知操作，支持 action=upload / mkdir / login / logout");
        }
        redirect(response, directoryUrl(context));
    }

    private void uploadFiles(DirectoryDefinition directory,
                             GatewayRequestContext context,
                             Path root,
                             Path dir) throws IOException {
        if (!directory.isUpload()) {
            throw new GatewayException(403, "DIRECTORY_UPLOAD_DISABLED", "该共享目录不允许上传文件");
        }
        if (DirectoryUploadRequest.isStreaming(context.endpoint(), context.request())) {
            storeStreamedFile(directory, root, dir, context.request());
            return;
        }
        Map<String, UploadedFile> files = context.files();
        if (files.isEmpty()) {
            throw new GatewayException(400, "DIRECTORY_UPLOAD_EMPTY",
                    "没有收到上传文件（请求需为 multipart/form-data 并包含文件字段）");
        }
        for (UploadedFile file : files.values()) {
            storeUploadedFile(directory, root, dir, file);
        }
    }

    /**
     * 流式上传：请求体就是文件字节，直接写到同目录的临时文件再改名，
     * 不经过内存与 multipart 解析，所以只受 {@code directory.max-upload-bytes} 约束。
     */
    private void storeStreamedFile(DirectoryDefinition directory,
                                   Path root,
                                   Path dir,
                                   HttpServletRequest request) throws IOException {
        String name = safeName(directory, DirectoryUploadRequest.filename(request), true);
        long limit = directory.getMaxUploadBytes();
        long declared = request.getContentLengthLong();
        if (limit > 0 && declared > limit) {
            throw new GatewayException(413, "DIRECTORY_UPLOAD_TOO_LARGE",
                    "文件 " + name + " 超过上传上限 " + formatSize(limit));
        }
        Path dest = writableTarget(root, dir, name);
        boolean exists = Files.exists(dest, LinkOption.NOFOLLOW_LINKS);
        if (exists) {
            if (Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
                throw new GatewayException(409, "DIRECTORY_NAME_CONFLICT", "同名目录已存在: " + name);
            }
            if (!directory.isOverwrite()) {
                throw new GatewayException(409, "DIRECTORY_FILE_EXISTS",
                        "文件已存在: " + name + "（需要覆盖请配置 directory.overwrite=true）");
            }
        }
        Path temp = Files.createTempFile(dir, ".upload-", ".tmp");
        try {
            try (InputStream in = new SizeLimitedInputStream(
                    request.getInputStream(), limit, name, formatSize(limit))) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                if (exists) {
                    Files.move(temp, dest, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.move(temp, dest);
                }
            } catch (FileAlreadyExistsException ex) {
                throw new GatewayException(409, "DIRECTORY_FILE_EXISTS", "文件已存在: " + name);
            } catch (IOException ex) {
                throw new GatewayException(500, "DIRECTORY_WRITE_FAILED",
                        "写入文件失败: " + name + "（" + ex.getMessage() + "）", ex);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** 读流时累计字节数，超过上限立刻中断，避免超大文件把磁盘写满。 */
    private static final class SizeLimitedInputStream extends FilterInputStream {

        private final long limit;

        private final String name;

        private final String limitLabel;

        private long count;

        private SizeLimitedInputStream(InputStream in, long limit, String name, String limitLabel) {
            super(in);
            this.limit = limit;
            this.name = name;
            this.limitLabel = limitLabel;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) {
                count(1);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0) {
                count(read);
            }
            return read;
        }

        private void count(int size) {
            if (limit <= 0) {
                return;
            }
            count += size;
            if (count > limit) {
                throw new GatewayException(413, "DIRECTORY_UPLOAD_TOO_LARGE",
                        "文件 " + name + " 超过上传上限 " + limitLabel);
            }
        }
    }

    private void storeUploadedFile(DirectoryDefinition directory,
                                   Path root,
                                   Path dir,
                                   UploadedFile file) throws IOException {
        String name = safeName(directory, file.filename(), true);
        if (directory.getMaxUploadBytes() > 0 && file.size() > directory.getMaxUploadBytes()) {
            throw new GatewayException(413, "DIRECTORY_UPLOAD_TOO_LARGE",
                    "文件 " + name + " 超过上传上限 " + formatSize(directory.getMaxUploadBytes()));
        }
        Path dest = writableTarget(root, dir, name);
        boolean exists = Files.exists(dest, LinkOption.NOFOLLOW_LINKS);
        if (exists) {
            if (Files.isDirectory(dest, LinkOption.NOFOLLOW_LINKS)) {
                throw new GatewayException(409, "DIRECTORY_NAME_CONFLICT", "同名目录已存在: " + name);
            }
            if (!directory.isOverwrite()) {
                throw new GatewayException(409, "DIRECTORY_FILE_EXISTS",
                        "文件已存在: " + name + "（需要覆盖请配置 directory.overwrite=true）");
            }
        }
        try {
            if (exists) {
                Files.write(dest, file.content(),
                        StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            } else {
                Files.write(dest, file.content(),
                        StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW);
            }
        } catch (FileAlreadyExistsException ex) {
            throw new GatewayException(409, "DIRECTORY_FILE_EXISTS", "文件已存在: " + name);
        } catch (IOException ex) {
            throw new GatewayException(500, "DIRECTORY_WRITE_FAILED",
                    "写入文件失败: " + name + "（" + ex.getMessage() + "）", ex);
        }
    }

    private void createDirectory(DirectoryDefinition directory,
                                 GatewayRequestContext context,
                                 Path root,
                                 Path dir) throws IOException {
        if (!directory.isMkdir()) {
            throw new GatewayException(403, "DIRECTORY_MKDIR_DISABLED", "该共享目录不允许新建目录");
        }
        List<String> segments = directorySegments(directory, context.form().get("name"));
        Path current = dir;
        for (String segment : segments) {
            current = writableTarget(root, current, segment);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new GatewayException(409, "DIRECTORY_NAME_EXISTS",
                            "同名文件已存在: " + segment);
                }
                // 已存在的层级直接复用，但必须确认它没有通过软链接跑到根目录外面
                ensureInsideRoot(root, current);
                continue;
            }
            try {
                Files.createDirectory(current);
            } catch (FileAlreadyExistsException ex) {
                throw new GatewayException(409, "DIRECTORY_NAME_EXISTS", "同名文件或目录已存在: " + segment);
            } catch (IOException ex) {
                throw new GatewayException(500, "DIRECTORY_WRITE_FAILED",
                        "新建目录失败: " + segment + "（" + ex.getMessage() + "）", ex);
            }
        }
    }

    /**
     * 新建目录支持多级写法（如 {@code docs/2026/11}）：按 {@code /} 或 {@code \} 拆段，
     * 逐段做名称校验，多余的分隔符（空段）忽略，层级数受 {@link #MAX_DIRECTORY_DEPTH} 限制。
     */
    private List<String> directorySegments(DirectoryDefinition directory, String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new GatewayException(400, "DIRECTORY_NAME_INVALID", "目录名不能为空");
        }
        List<String> segments = new ArrayList<>();
        for (String candidate : value.replace('\\', '/').split("/")) {
            String segment = candidate.trim();
            if (segment.isEmpty()) {
                continue;
            }
            if (segments.size() >= MAX_DIRECTORY_DEPTH) {
                throw new GatewayException(400, "DIRECTORY_NAME_INVALID",
                        "目录层级不能超过 " + MAX_DIRECTORY_DEPTH + " 层");
            }
            segments.add(validateName(directory, segment));
        }
        if (segments.isEmpty()) {
            throw new GatewayException(400, "DIRECTORY_NAME_INVALID", "目录名不能为空");
        }
        return segments;
    }

    /**
     * 只允许在当前目录下创建条目：拒绝路径分隔符、保留名、隐藏名与指向目录外的软链接。
     *
     * @param stripPath 上传文件名允许去掉浏览器带上的目录前缀；新建目录逐段校验时不剥离
     */
    private String safeName(DirectoryDefinition directory, String raw, boolean stripPath) {
        String value = raw == null ? "" : raw.trim();
        if (stripPath) {
            int separator = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
            if (separator >= 0) {
                value = value.substring(separator + 1).trim();
            }
        }
        return validateName(directory, value);
    }

    private String validateName(DirectoryDefinition directory, String value) {
        if (value.isEmpty() || ".".equals(value) || "..".equals(value)) {
            throw new GatewayException(400, "DIRECTORY_NAME_INVALID", "名称不能为空，也不能是 . 或 ..");
        }
        if (value.length() > 255) {
            throw new GatewayException(400, "DIRECTORY_NAME_INVALID", "名称长度不能超过 255 个字符");
        }
        for (char ch : value.toCharArray()) {
            if (ch < 0x20 || "/\\:*?\"<>|".indexOf(ch) >= 0) {
                throw new GatewayException(400, "DIRECTORY_NAME_INVALID",
                        "名称不能包含 / \\ : * ? \" < > | 或控制字符: " + value);
            }
        }
        if (value.endsWith(".") || value.endsWith(" ")) {
            throw new GatewayException(400, "DIRECTORY_NAME_INVALID", "名称不能以点或空格结尾: " + value);
        }
        String base = value.contains(".") ? value.substring(0, value.indexOf('.')) : value;
        if (WINDOWS_RESERVED.contains(base.toLowerCase(Locale.ROOT))) {
            throw new GatewayException(400, "DIRECTORY_NAME_INVALID", "名称是系统保留名: " + value);
        }
        if (!directory.isShowHidden() && value.startsWith(".")) {
            throw new GatewayException(403, "DIRECTORY_HIDDEN", "该共享目录不允许创建隐藏文件");
        }
        return value;
    }

    private Path writableTarget(Path root, Path dir, String name) {
        Path dest = dir.resolve(name).normalize();
        if (!dest.startsWith(root)) {
            throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止写入共享目录之外的路径");
        }
        if (Files.isSymbolicLink(dest)) {
            throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止通过软链接写入共享目录之外的路径");
        }
        return dest;
    }

    /** 已存在的目录可能是指向根目录外的软链接，用真实路径再确认一次。 */
    private void ensureInsideRoot(Path root, Path path) {
        try {
            if (!path.toRealPath().startsWith(root.toRealPath())) {
                throw new GatewayException(403, "DIRECTORY_TRAVERSAL",
                        "禁止通过软链接写入共享目录之外的路径");
            }
        } catch (NoSuchFileException ex) {
            // 目标尚未创建，父级已在根内，交给后续创建步骤
        } catch (IOException ex) {
            throw new GatewayException(500, "DIRECTORY_WRITE_FAILED",
                    "校验目录路径失败（" + ex.getMessage() + "）", ex);
        }
    }

    private String directoryUrl(GatewayRequestContext context) {
        String path = requestPath(context.request());
        if (!path.endsWith("/")) {
            path = path + "/";
        }
        return context.request().getContextPath() + path;
    }

    private String currentUrl(GatewayRequestContext context) {
        String url = context.request().getContextPath() + requestPath(context.request());
        String query = context.request().getQueryString();
        return query == null || query.isBlank() ? url : url + "?" + query;
    }

    private void redirect(HttpServletResponse response, String location) {
        response.setStatus(303);
        response.setHeader(HttpHeaders.LOCATION, location);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    private void sleepQuietly() {
        try {
            Thread.sleep(150L);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private String pageCsp() {
        return "default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; "
                + "connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'";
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
        applyTransferLinks(directory, root, entries);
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
        String contextPath = context.request().getContextPath();
        templateContext.setVariable("contextPath", contextPath);
        templateContext.setVariable("scriptSrc", contextPath + "/gateway/directory.js");
        templateContext.setVariable("actionUrl", directoryUrl(context));
        templateContext.setVariable("authEnabled", directory.isAuthConfigured());
        templateContext.setVariable("authUser", directory.isAuthConfigured()
                ? authService.sessionUser(context.request(), context.endpoint().getId(), directory.getAuth())
                : null);
        templateContext.setVariable("uploadEnabled", directory.isUpload());
        // 分片上传只在「配了 transfer + 模块在线」时开放；否则前端继续走单请求流式上传
        boolean chunkUpload = directory.isUpload() && directory.isTransferConfigured()
                && transferBridge.getIfAvailable() != null;
        templateContext.setVariable("chunkUploadEnabled", chunkUpload);
        templateContext.setVariable("chunkSize", chunkUpload
                ? directory.getTransfer().effectiveChunkSize() : 0);
        templateContext.setVariable("chunkBaseUrl", contextPath + "/__gateway/directory-chunks");
        templateContext.setVariable("chunkDir", displayPath);
        templateContext.setVariable("mkdirEnabled", directory.isMkdir());
        templateContext.setVariable("overwriteEnabled", directory.isOverwrite());
        templateContext.setVariable("maxUploadBytes", directory.getMaxUploadBytes());
        templateContext.setVariable("maxUploadLabel",
                directory.getMaxUploadBytes() > 0 ? formatSize(directory.getMaxUploadBytes()) : "不限");

        String html = templateEngine.process("gateway/directory", templateContext);
        byte[] bytes = html.getBytes(charset);
        response.setContentType("text/html;charset=" + charset.name());
        response.setCharacterEncoding(charset.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Content-Security-Policy", pageCsp());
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
        // 有传输模块文件记录的，直接签一个短时效直链让浏览器去下载：
        // Range、断点、限速都由 transfer 处理，网关不再占着线程搬几百 GB
        if (!indexMode && redirectToTransfer(directory, context, response, real)) {
            return;
        }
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

    /**
     * 尝试把本次下载转成 transfer 的签名直链。
     *
     * @return true 表示已写出 302，调用方应立即返回；false 表示该文件没有传输记录，继续本地流
     */
    private boolean redirectToTransfer(DirectoryDefinition directory,
                                       GatewayRequestContext context,
                                       HttpServletResponse response,
                                       Path real) throws IOException {
        TransferDirectoryBridge bridge = transferBridge == null ? null : transferBridge.getIfAvailable();
        if (bridge == null || !directory.isTransferConfigured()) {
            return false;
        }
        Path root = resolveRoot(placeholderResolver.render(directory.getPath(), context));
        bridge.validateResolvedRoot(directory, root);
        String relPath = root.relativize(real).toString().replace('\\', '/');
        String fileId = bridge.fileIds(directory.getTransfer().getRootId(), List.of(relPath)).get(relPath);
        if (fileId == null) {
            return false;
        }
        response.setStatus(302);
        response.setHeader(HttpHeaders.LOCATION, bridge.signedDownloadUrl(fileId));
        return true;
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
                entries.add(entry(name, childReal, childDirectory, root));
            }
        } catch (AccessDeniedException ex) {
            throw new GatewayException(403, "DIRECTORY_FORBIDDEN", "没有权限读取该目录");
        }
        entries.sort(entryComparator());
        return new Listing(entries, truncated);
    }

    /**
     * 给目录列表补上传输模块的 fileId 与签名下载链接。
     *
     * <p>只对「有文件记录」的条目生效：直接拷进磁盘、没经过传输模块的文件没有 fileId，
     * 链接保持网关自己的下载地址，行为不变。</p>
     */
    private void applyTransferLinks(DirectoryDefinition directory, Path root,
                                    List<Map<String, Object>> entries) {
        TransferDirectoryBridge bridge = transferBridge == null ? null : transferBridge.getIfAvailable();
        if (bridge == null || !directory.isTransferConfigured() || entries.isEmpty()) {
            return;
        }
        bridge.validateResolvedRoot(directory, root);
        String rootId = directory.getTransfer().getRootId();
        List<String> relPaths = entries.stream()
                .filter(item -> !(Boolean) item.get("directory"))
                .filter(item -> item.get("relPath") instanceof String)
                .map(item -> (String) item.get("relPath"))
                .toList();
        if (relPaths.isEmpty()) {
            return;
        }
        Map<String, String> ids = bridge.fileIds(rootId, relPaths);
        for (Map<String, Object> item : entries) {
            if (!(item.get("relPath") instanceof String relPath)) {
                continue;
            }
            String fileId = ids.get(relPath);
            if (fileId != null) {
                item.put("fileId", fileId);
                // 覆盖网关自己的相对下载地址：浏览器直接走 transfer，Range/限速/断点都由它处理
                item.put("downloadHref", bridge.signedDownloadUrl(fileId));
            }
        }
    }

    private Map<String, Object> entry(String name, Path real, boolean directory, Path root) {
        String href = UriUtils.encodePathSegment(name, StandardCharsets.UTF_8) + (directory ? "/" : "");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", name);
        entry.put("directory", directory);
        entry.put("href", href);
        // 相对根路径：只给桥接层查 fileId 用，模板不展示
        entry.put("relPath", root.relativize(real).toString().replace('\\', '/'));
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
