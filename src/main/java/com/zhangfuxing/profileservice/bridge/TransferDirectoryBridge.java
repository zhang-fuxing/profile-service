package com.zhangfuxing.profileservice.bridge;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.dto.ChunkResult;
import com.zhangfuxing.profileservice.filetransfer.dto.HugeInitResult;
import com.zhangfuxing.profileservice.filetransfer.dto.UploadedFile;
import com.zhangfuxing.profileservice.filetransfer.enums.OverwritePolicy;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import com.zhangfuxing.profileservice.filetransfer.storage.FileLinkService;
import com.zhangfuxing.profileservice.filetransfer.storage.HugeFileStorage;
import com.zhangfuxing.profileservice.filetransfer.storage.StorageRegistry;
import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 目录端点与文件传输模块之间的桥。
 *
 * <p>只做三件事，不搬字节：</p>
 * <ol>
 *   <li>启动/热加载时校验 {@code directory.transfer.root-id} 是否存在、两边路径是否同一个目录；</li>
 *   <li>目录列表按 {@code relPath} 批量查 fileId（一次查询，不按文件逐个查）；</li>
 *   <li>给有 fileId 的文件签发带时效的下载直链，让浏览器绕过网关直接走 transfer。</li>
 * </ol>
 *
 * <p>下载用签名链接而不是会话 Cookie：签名只对单个 fileId 有效、有明确过期时间，
 * 公开目录也能安全使用；不需要把 transfer 的 API Key 暴露给浏览器。</p>
 */
@Component
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
public class TransferDirectoryBridge {

    /** 文件记录状态：0 在用，1 回收站 */
    private static final int STATUS_ACTIVE = 0;

    private final StorageRegistry roots;

    private final FileRecordRepository records;

    private final FileLinkService links;

    private final HugeFileStorage storage;

    private final String prefix;

    public TransferDirectoryBridge(StorageRegistry roots,
                                   FileRecordRepository records,
                                   FileLinkService links,
                                   HugeFileStorage storage,
                                   @Value("${transfer.web.prefix:/transfer}") String prefix) {
        this.roots = roots;
        this.records = records;
        this.links = links;
        this.storage = storage;
        this.prefix = normalize(prefix);
    }

    /**
     * 校验目录的 transfer 段配置。加载端点时调用，配置错直接启动失败。
     *
     * @param directory 目录定义
     * @throws GatewayException root-id 不存在或 mode 不支持时抛出
     */
    public void validate(DirectoryDefinition directory) {
        DirectoryDefinition.TransferOptions options = directory.getTransfer();
        if (options == null || options.getRootId() == null || options.getRootId().isBlank()) {
            return;
        }
        requireRoot(options.getRootId());
        String mode = options.getMode();
        if (mode != null && !"chunked".equalsIgnoreCase(mode) && !"proxy".equalsIgnoreCase(mode)) {
            throw new GatewayException(500, "DIRECTORY_TRANSFER_MODE_INVALID",
                    "directory.transfer.mode 只支持 chunked 或 proxy，当前为 " + mode);
        }
        if (options.getChunkSize() < 0) {
            throw new GatewayException(500, "DIRECTORY_TRANSFER_CHUNK_SIZE_INVALID",
                    "directory.transfer.chunk-size 不能为负数");
        }
    }

    /**
     * 运行时校验：目录实际解析出的根路径必须与 transfer 的安全目录是同一个真实路径。
     *
     * <p>只校验配置而不校验运行时路径是不够的：{@code path} 支持占位符，加载时可能拿不到最终值，
     * 等到第一次请求才发现「浏览 A、落盘 B」就晚了。</p>
     */
    public void validateResolvedRoot(DirectoryDefinition directory, Path resolvedRoot) {
        DirectoryDefinition.TransferOptions options = directory.getTransfer();
        if (options == null || options.getRootId() == null || options.getRootId().isBlank()) {
            return;
        }
        StorageRegistry.RootEntry root = requireRoot(options.getRootId());
        try {
            if (!resolvedRoot.toRealPath().equals(root.realPath())) {
                throw new GatewayException(500, "DIRECTORY_TRANSFER_PATH_MISMATCH",
                        "目录端点与传输模块指向不同路径: " + resolvedRoot + " != " + root.realPath());
            }
        } catch (java.io.IOException e) {
            throw new GatewayException(500, "DIRECTORY_TRANSFER_PATH_INVALID",
                    "无法解析目录真实路径: " + resolvedRoot, e);
        }
    }

    /**
     * 批量查询文件 id。
     *
     * @param rootId   安全目录 id
     * @param relPaths 相对路径集合（正斜杠分隔）
     * @return relPath → fileId；没有记录的文件不在返回值里
     */
    public Map<String, String> fileIds(String rootId, Collection<String> relPaths) {
        if (relPaths == null || relPaths.isEmpty()) {
            return Map.of();
        }
        List<com.zhangfuxing.profileservice.filetransfer.entity.FileRecord> found =
                records.findByRootIdAndStatusAndRelPathIn(rootId, STATUS_ACTIVE, relPaths);
        Map<String, String> result = new HashMap<>(found.size());
        for (com.zhangfuxing.profileservice.filetransfer.entity.FileRecord record : found) {
            result.put(record.getRelPath(), record.getFileId());
        }
        return result;
    }

    /**
     * 签发下载直链。
     *
     * @param fileId 文件 id
     * @return 形如 {@code /transfer/api/v1/files/xxx/download?expires=...&signature=...}
     */
    public String signedDownloadUrl(String fileId) {
        return links.issue(fileId, null, prefix);
    }

    /** 当前传输模块的前缀，供页面拼接上传地址 */
    public String prefix() {
        return prefix;
    }

    // ---------------------------------------------------------------- 分片上传

    /**
     * 初始化一个分片上传会话。
     *
     * <p>目录端点的上传权限由目录自己的会话/公开策略控制，这里不再要求 transfer 的 API Key：
     * 调用方是同进程的网关，拿到的是「已通过目录鉴权的用户」，不会把传输模块的全量 API 暴露给浏览器。</p>
     *
     * <p>同名文件按 {@code RENAME} 处理，与网关原有的「自动追加序号」行为一致。</p>
     */
    public HugeInitResult initUpload(String rootId, String relPath, long totalSize, int chunkSize) {
        try {
            return storage.init(rootId, relPath, totalSize, chunkSize > 0 ? chunkSize : null,
                    OverwritePolicy.RENAME, true, null);
        } catch (BizException e) {
            throw new GatewayException(400, "DIRECTORY_UPLOAD_REJECTED", e.getMessage());
        }
    }

    /** 写一个分片；长度由调用方从请求头取，缺失时传 -1 交给存储层按会话推算 */
    public ChunkResult writeChunk(String uploadId, int chunkIndex, InputStream in,
                                  long contentLength, String crc32Hex) {
        try {
            return storage.writeChunk(uploadId, chunkIndex, in, contentLength, crc32Hex);
        } catch (BizException e) {
            throw new GatewayException(400, "DIRECTORY_UPLOAD_CHUNK_REJECTED", e.getMessage());
        }
    }

    /** 合并分片并落盘，返回最终文件（含 fileId，目录页可据此发签名直链） */
    public UploadedFile completeUpload(String uploadId) {
        try {
            return storage.complete(uploadId, null);
        } catch (BizException e) {
            throw new GatewayException(400, "DIRECTORY_UPLOAD_COMPLETE_REJECTED", e.getMessage());
        }
    }

    private StorageRegistry.RootEntry requireRoot(String rootId) {
        try {
            return roots.require(rootId);
        } catch (BizException e) {
            throw new GatewayException(500, "DIRECTORY_TRANSFER_ROOT_UNKNOWN",
                    "directory.transfer.root-id 未在 file.storage.safe-roots 中声明: " + rootId);
        }
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank() || "/".equals(value.trim())) {
            return "";
        }
        String result = value.trim();
        if (!result.startsWith("/")) {
            result = "/" + result;
        }
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
