package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.dto.BatchInitRequest;
import com.zhangfuxing.profileservice.filetransfer.dto.ChunkResult;
import com.zhangfuxing.profileservice.filetransfer.dto.HugeInitResult;
import com.zhangfuxing.profileservice.filetransfer.dto.HugeStatus;
import com.zhangfuxing.profileservice.filetransfer.dto.InstantResult;
import com.zhangfuxing.profileservice.filetransfer.dto.ResumeItem;
import com.zhangfuxing.profileservice.filetransfer.dto.ResumeQueryRequest;
import com.zhangfuxing.profileservice.filetransfer.dto.UploadedFile;
import com.zhangfuxing.profileservice.filetransfer.entity.UploadSession;
import com.zhangfuxing.profileservice.filetransfer.enums.OverwritePolicy;
import com.zhangfuxing.profileservice.filetransfer.storage.HugeFileStorage;
import com.zhangfuxing.profileservice.filetransfer.storage.InstantUploadService;
import com.zhangfuxing.profileservice.filetransfer.storage.PathGuard;
import com.zhangfuxing.profileservice.filetransfer.storage.QuotaService;
import com.zhangfuxing.profileservice.filetransfer.storage.StorageRegistry;
import com.zhangfuxing.profileservice.filetransfer.storage.TransferLimiter;
import com.zhangfuxing.profileservice.filetransfer.storage.TransferTracker;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 上传接口，全系统只有这一套协议。
 *
 * <p>三种用法共用同一个落盘内核（{@link HugeFileStorage}），区别只在请求次数：</p>
 * <pre>
 * 小文件：PUT  /one                             一口气传完，1 次往返
 * 大文件：POST /init → PUT /{id}/chunk/{n} → POST /{id}/complete    可续传、可并发、可乱序
 * 目录：  POST /init-batch → 逐个文件按上面两种方式传 → POST /status-batch 查进度
 * </pre>
 *
 * <p>没有 multipart：请求体就是文件原始字节，字段一律走 query。容器不再需要
 * 把整个文件先落一遍临时盘（{@code file-size-threshold: 0} 时代的双倍写放大到此为止）。</p>
 *
 * <p>秒传不单独开口子：{@code /init} 带上 {@code sha256}，命中就返回 {@code skipped=true}
 * 和最终 {@code fileId}，客户端不用再发一次「先问问有没有」的请求。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/upload")
public class UploadController {

    private final HugeFileStorage storage;
    private final InstantUploadService instantService;
    private final StorageRegistry registry;
    private final PathGuard pathGuard;
    private final FileStorageProperties properties;
    private final TransferLimiter limiter;
    private final QuotaService quotaService;
    private final TransferTracker tracker;

    public UploadController(HugeFileStorage storage,
                            InstantUploadService instantService,
                            StorageRegistry registry,
                            PathGuard pathGuard,
                            FileStorageProperties properties,
                            TransferLimiter limiter,
                            QuotaService quotaService,
                            TransferTracker tracker) {
        this.storage = storage;
        this.instantService = instantService;
        this.registry = registry;
        this.pathGuard = pathGuard;
        this.properties = properties;
        this.limiter = limiter;
        this.quotaService = quotaService;
        this.tracker = tracker;
    }

    // ------------------------------------------------------------------ 初始化

    /**
     * 初始化分片会话。同一路径重复调用会复用未完成的会话（{@code resume=true} 时），天然支持断点续传。
     *
     * @param sha256 可选。带了就先尝试秒传：命中直接返回 {@code skipped=true} 与最终 fileId，
     *               一个字节都不用传；未命中照常建会话
     */
    @PostMapping("/init")
    public ApiResult<HugeInitResult> init(@RequestParam String rootId,
                                          @RequestParam String relPath,
                                          @RequestParam long totalSize,
                                          @RequestParam(required = false) Integer chunkSize,
                                          @RequestParam(required = false) String overwritePolicy,
                                          @RequestParam(defaultValue = "true") boolean resume,
                                          @RequestParam(value = "maxSpeed", defaultValue = "0") long maxSpeed,
                                          @RequestParam(required = false) String sha256) {
        registry.require(rootId);
        OverwritePolicy policy = OverwritePolicy.parse(overwritePolicy, properties.getDefaultOverwritePolicy());

        if (StringUtils.hasText(sha256)) {
            InstantResult instant = instantService.instant(rootId, relPath, totalSize, sha256, policy);
            if (instant.hit()) {
                log.info("秒传命中 {} -> {}（{}）", relPath, instant.file().getRelPath(), instant.strategy());
                return ApiResult.ok(HugeInitResult.done(rootId, instant.file(), HugeInitResult.SKIP_INSTANT));
            }
            log.debug("秒传未命中 {}：{}", relPath, instant.message());
        }

        return ApiResult.ok(storage.init(rootId, relPath, totalSize, chunkSize, policy, resume,
                limiter.taskRate(maxSpeed)));
    }

    /**
     * 目录整体初始化：一次把目录下所有文件（含超大文件）的会话建好。
     *
     * <p>这是「目录里有几百 GB 文件」的推荐姿势——先报清单再逐个分片传，
     * 空目录用 {@code dirs} 单独声明。原来那种「客户端压成一个 zip 再让服务端解」的做法
     * 已经去掉：要先攒完整包、要双倍磁盘、还要防 zip bomb 与路径穿越，一个好处都没换来。</p>
     */
    @PostMapping("/init-batch")
    public ApiResult<BatchInitRequest.Result> initBatch(@RequestBody BatchInitRequest request) {
        if (!StringUtils.hasText(request.getRootId())) {
            throw new BizException(40021, "rootId 不能为空");
        }
        registry.require(request.getRootId());
        if (request.getFiles() == null || request.getFiles().isEmpty()) {
            throw new BizException(40022, "files 不能为空");
        }
        if (request.getFiles().size() > properties.getMaxFilesPerRequest()) {
            throw new BizException(40010, "单次初始化文件数超过上限 " + properties.getMaxFilesPerRequest());
        }

        OverwritePolicy policy = OverwritePolicy.parse(
                request.getOverwritePolicy(), properties.getDefaultOverwritePolicy());
        BatchInitRequest.Result result = new BatchInitRequest.Result();

        // 先建空目录，保证目录结构里没有文件的层级也能还原
        if (request.getDirs() != null) {
            for (String dir : request.getDirs()) {
                try {
                    Path path = pathGuard.resolve(request.getRootId(), dir);
                    Files.createDirectories(path);
                    result.getCreatedDirs().add(dir);
                } catch (Exception e) {
                    result.getErrors().put(dir, e.getMessage());
                }
            }
        }

        for (BatchInitRequest.Item item : request.getFiles()) {
            try {
                result.getSessions().add(storage.init(request.getRootId(), item.getRelPath(),
                        item.getSize(), request.getChunkSize(), policy, true, null));
            } catch (Exception e) {
                log.warn("初始化会话失败 [{}]: {}", item.getRelPath(), e.getMessage());
                result.getErrors().put(item.getRelPath(), e.getMessage());
            }
        }
        return ApiResult.ok(result);
    }

    // ------------------------------------------------------------------ 单片直传

    /**
     * 单片直传：请求体是文件原始字节，一次往返落盘。
     *
     * <p>给「小文件但数量多」的场景用——分片协议要 init / chunk / complete 三次往返，
     * 传 5000 个小文件就多出 1 万次请求。这里在服务端把三步合成一步，落盘内核仍是同一套。</p>
     *
     * <p>必须带准确的 {@code Content-Length}：服务端要靠它在写之前预分配、校验水位与配额。
     * 超过 {@code max-file-size} 直接 413，让客户端改走分片。</p>
     */
    @PutMapping("/one")
    public ApiResult<UploadedFile> one(@RequestParam String rootId,
                                       @RequestParam String relPath,
                                       @RequestParam(required = false) String overwritePolicy,
                                       @RequestParam(value = "maxSpeed", defaultValue = "0") long maxSpeed,
                                       HttpServletRequest request) {
        registry.require(rootId);
        long declared = request.getContentLengthLong();
        if (declared <= 0) {
            throw new BizException(40024, "单片直传必须携带 Content-Length，且长度不能为 0");
        }
        OverwritePolicy policy = OverwritePolicy.parse(overwritePolicy, properties.getDefaultOverwritePolicy());
        try (TransferLimiter.Session session = limiter.openUpload(request, "ONE", null, relPath, maxSpeed);
             QuotaService.Reservation reservation = quotaService.reserve(declared);
             InputStream in = session.wrap(request.getInputStream())) {
            UploadedFile uploaded = storage.oneShot(rootId, relPath, in, declared, policy);
            reservation.commit();
            return ApiResult.ok(uploaded);
        } catch (IOException e) {
            throw new BizException(50011, "读取上传数据失败: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 分片

    /**
     * 上传单个分片。请求体直接是分片的原始字节，不要用 multipart 包装，
     * 既省一层解析开销，也更方便客户端按字节切片。
     */
    @PutMapping("/{uploadId}/chunk/{index}")
    public ApiResult<ChunkResult> chunk(@PathVariable String uploadId,
                                        @PathVariable int index,
                                        HttpServletRequest request) {
        long declared = request.getContentLengthLong();
        String crc32 = request.getHeader("X-Chunk-Crc32");
        UploadSession meta = storage.sessionOf(uploadId);
        String label = meta == null ? uploadId : meta.getRelPath();
        long taskSpeed = meta == null || meta.getMaxSpeed() == null ? 0L : meta.getMaxSpeed();
        try (TransferLimiter.Session session = limiter.openUpload(request, "CHUNK", uploadId, label, taskSpeed);
             InputStream in = session.wrap(request.getInputStream())) {
            return ApiResult.ok(storage.writeChunk(uploadId, index, in, declared, crc32));
        } catch (IOException e) {
            throw new BizException(50011, "读取分片数据失败: " + e.getMessage());
        }
    }

    @GetMapping("/{uploadId}")
    public ApiResult<HugeStatus> status(@PathVariable String uploadId) {
        return ApiResult.ok(storage.status(uploadId));
    }

    /**
     * 批量断点查询：整个目录的清单一次报上来，拿回每个文件是已完成、传到第几片、还是没开始。
     */
    @PostMapping("/status-batch")
    public ApiResult<List<ResumeItem>> statusBatch(@RequestBody ResumeQueryRequest request) {
        if (!StringUtils.hasText(request.getRootId())) {
            throw new BizException(40021, "rootId 不能为空");
        }
        registry.require(request.getRootId());
        if (request.getFiles() == null || request.getFiles().isEmpty()) {
            throw new BizException(40022, "files 不能为空");
        }
        if (request.getFiles().size() > properties.getMaxFilesPerRequest()) {
            throw new BizException(40010, "单次查询文件数超过上限 " + properties.getMaxFilesPerRequest());
        }
        return ApiResult.ok(storage.statusBatch(request.getRootId(), request.getFiles()));
    }

    /**
     * 完成上传。
     *
     * <p>合并成功后立刻把这次传输从实时面板摘掉，别让控制台显示「已完成但速率还在跑」。</p>
     *
     * @param sha256 可选，传了会全量读盘校验；几百 GB 场景建议只在关键文件上开启
     */
    @PostMapping("/{uploadId}/complete")
    public ApiResult<UploadedFile> complete(@PathVariable String uploadId,
                                            @RequestParam(required = false) String sha256) {
        UploadedFile uploaded = storage.complete(uploadId, sha256);
        tracker.finish(uploadId);
        return ApiResult.ok(uploaded);
    }

    @DeleteMapping("/{uploadId}")
    public ApiResult<String> cancel(@PathVariable String uploadId) {
        storage.cancel(uploadId);
        // 取消后同样立刻摘掉，否则十几秒内那一行还会挂在那里
        tracker.finish(uploadId);
        return ApiResult.ok("已取消");
    }
}
