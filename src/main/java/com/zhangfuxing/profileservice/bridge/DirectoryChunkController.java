package com.zhangfuxing.profileservice.bridge;

import com.zhangfuxing.profileservice.filetransfer.dto.ChunkResult;
import com.zhangfuxing.profileservice.filetransfer.dto.HugeInitResult;
import com.zhangfuxing.profileservice.filetransfer.dto.UploadedFile;
import com.zhangfuxing.profileservice.filetransfer.storage.StorageRegistry;
import com.zhangfuxing.profileservice.gateway.core.GatewayRegistry;
import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.render.DirectoryAuthService;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 目录页面的分片上传入口。
 *
 * <p>为什么不复用目录端点自己的 {@code POST ?action=chunk}：网关在构建请求上下文时会预读
 * 请求体给模板/SpEL 用，等目录渲染器拿到输入流时已经是空的；分片请求必须独占请求体。
 * 所以分片接口挂到 {@code /__gateway/directory-chunks}，由这个 Controller 直接读原始流。</p>
 *
 * <p>权限模型：浏览器只与网关对话，凭据是目录自己的会话 Cookie（或公开可写策略），
 * 网关在同一进程内调用传输模块的存储层。transfer 的 API Key 不会下发给浏览器。</p>
 */
@RestController
@RequestMapping("/__gateway/directory-chunks")
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
public class DirectoryChunkController {

    /** 文件名长度上限（字节），与主流文件系统一致 */
    private static final int MAX_NAME_BYTES = 255;

    private final GatewayRegistry gatewayRegistry;

    private final DirectoryAuthService authService;

    private final StorageRegistry roots;

    private final TransferDirectoryBridge bridge;

    public DirectoryChunkController(GatewayRegistry gatewayRegistry,
                                    DirectoryAuthService authService,
                                    StorageRegistry roots,
                                    TransferDirectoryBridge bridge) {
        this.gatewayRegistry = gatewayRegistry;
        this.authService = authService;
        this.roots = roots;
        this.bridge = bridge;
    }

    /**
     * 初始化分片会话。
     *
     * <p>{@code resume=true} 让传输模块复用同路径、同大小的未完成会话，返回已落的分片号，
     * 前端据此只补传缺片——刷新页面后重新选同一个文件即可续传。</p>
     *
     * @param endpoint 目录端点 id
     * @param dir      当前目录相对安全根的位置，根目录传空
     * @param filename 上传后的文件名（不含路径）
     * @param size     文件总字节数
     */
    @PostMapping("/init")
    public HugeInitResult init(HttpServletRequest request,
                               @RequestParam("endpoint") String endpoint,
                               @RequestParam(value = "dir", required = false) String dir,
                               @RequestParam("filename") String filename,
                               @RequestParam("size") long size) {
        DirectoryDefinition directory = writableDirectory(request, endpoint);
        String name = safeName(filename);
        assertSize(directory, size, name);
        String relPath = resolveRelPath(directory, dir, name);
        return bridge.initUpload(directory.getTransfer().getRootId(), relPath, size,
                directory.getTransfer().effectiveChunkSize());
    }

    /**
     * 写入一个分片；请求体就是分片字节。
     *
     * @param uploadId init 返回的会话 id
     * @param index    分片序号，从 0 开始
     */
    @PostMapping("/chunk")
    public ChunkResult chunk(HttpServletRequest request,
                             @RequestParam("endpoint") String endpoint,
                             @RequestParam("uploadId") String uploadId,
                             @RequestParam("index") int index) throws IOException {
        writableDirectory(request, endpoint);
        String crc = request.getHeader("X-Chunk-Crc32");
        try (InputStream in = request.getInputStream()) {
            return bridge.writeChunk(uploadId, index, in, request.getContentLengthLong(), crc);
        }
    }

    /**
     * 合并分片并落盘，返回 fileId 与签名下载直链。
     */
    @PostMapping("/complete")
    public Map<String, Object> complete(HttpServletRequest request,
                                        @RequestParam("endpoint") String endpoint,
                                        @RequestParam("uploadId") String uploadId) {
        writableDirectory(request, endpoint);
        UploadedFile file = bridge.completeUpload(uploadId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fileId", file.getFileId());
        body.put("fileName", file.getFileName());
        body.put("size", file.getSize());
        body.put("downloadHref", bridge.signedDownloadUrl(file.getFileId()));
        return body;
    }

    /**
     * 取端点对应的目录定义，并完成「可写 + 已配 transfer + 会话有效」三项检查。
     */
    private DirectoryDefinition writableDirectory(HttpServletRequest request, String endpointId) {
        EndpointDefinition endpoint = gatewayRegistry.snapshot().endpoints().stream()
                .filter(item -> endpointId.equals(item.getId()))
                .findFirst()
                .orElseThrow(() -> new GatewayException(404, "DIRECTORY_ENDPOINT_UNKNOWN",
                        "端点不存在: " + endpointId));
        DirectoryDefinition directory = endpoint.getResponse() == null
                ? null : endpoint.getResponse().getDirectory();
        if (directory == null) {
            throw new GatewayException(400, "DIRECTORY_ENDPOINT_NOT_DIRECTORY", "该端点不是目录端点: " + endpointId);
        }
        if (!directory.isUpload()) {
            throw new GatewayException(403, "DIRECTORY_UPLOAD_DISABLED", "该共享目录不允许上传文件");
        }
        if (!directory.isTransferConfigured()) {
            throw new GatewayException(400, "DIRECTORY_TRANSFER_DISABLED",
                    "该目录端点未配置 directory.transfer，不能使用分片上传");
        }
        if (directory.isAuthConfigured()
                && authService.sessionUser(request, endpoint.getId(), directory.getAuth()) == null) {
            throw new GatewayException(401, "DIRECTORY_UNAUTHORIZED", "该共享目录需要登录后上传");
        }
        return directory;
    }

    private String safeName(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new GatewayException(400, "DIRECTORY_PARAM_MISSING", "缺少文件名");
        }
        if (value.contains("/") || value.contains("\\") || value.contains("..")) {
            throw new GatewayException(400, "DIRECTORY_NAME_INVALID", "文件名不能包含路径: " + value);
        }
        if (value.startsWith(".") || value.startsWith("~")) {
            throw new GatewayException(403, "DIRECTORY_HIDDEN_DENIED", "不允许写入隐藏文件: " + value);
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
            throw new GatewayException(400, "DIRECTORY_NAME_TOO_LONG", "文件名过长（上限 " + MAX_NAME_BYTES + " 字节）");
        }
        return value;
    }

    private void assertSize(DirectoryDefinition directory, long size, String name) {
        if (size <= 0) {
            throw new GatewayException(400, "DIRECTORY_UPLOAD_SIZE_INVALID", "文件大小必须大于 0");
        }
        long limit = directory.getMaxUploadBytes();
        if (limit > 0 && size > limit) {
            throw new GatewayException(413, "DIRECTORY_UPLOAD_TOO_LARGE",
                    "文件 " + name + " 超过该目录的上传上限 " + limit + " 字节");
        }
    }

    /**
     * 把「当前目录 + 文件名」换成相对安全根的路径，并挡住越界。
     */
    private String resolveRelPath(DirectoryDefinition directory, String dir, String name) {
        StorageRegistry.RootEntry root;
        try {
            root = roots.require(directory.getTransfer().getRootId());
        } catch (RuntimeException e) {
            throw new GatewayException(500, "DIRECTORY_TRANSFER_ROOT_UNKNOWN",
                    "传输模块安全目录不存在: " + directory.getTransfer().getRootId());
        }
        String base = dir == null ? "" : dir.trim();
        while (base.startsWith("/")) {
            base = base.substring(1);
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String rel = base.isEmpty() ? name : base + "/" + name;
        Path target = root.realPath().resolve(rel).normalize();
        if (!target.startsWith(root.realPath())) {
            throw new GatewayException(403, "DIRECTORY_TRAVERSAL", "禁止写入安全目录之外的路径");
        }
        return root.realPath().relativize(target).toString().replace('\\', '/');
    }
}
