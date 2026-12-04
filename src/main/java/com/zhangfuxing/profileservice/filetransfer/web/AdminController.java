package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.dto.AuditView;
import com.zhangfuxing.profileservice.filetransfer.dto.PageView;
import com.zhangfuxing.profileservice.filetransfer.dto.RecordView;
import com.zhangfuxing.profileservice.filetransfer.dto.SessionCleanupResult;
import com.zhangfuxing.profileservice.filetransfer.dto.SessionPageView;
import com.zhangfuxing.profileservice.filetransfer.storage.AdminRecordService;
import com.zhangfuxing.profileservice.filetransfer.storage.DiskGuard;
import com.zhangfuxing.profileservice.filetransfer.storage.OrphanScanService;
import com.zhangfuxing.profileservice.filetransfer.storage.QuotaService;
import com.zhangfuxing.profileservice.filetransfer.storage.StorageRegistry;
import com.zhangfuxing.profileservice.filetransfer.storage.TransferLimiter;
import com.zhangfuxing.profileservice.filetransfer.storage.TransferTracker;
import com.zhangfuxing.profileservice.filetransfer.storage.UploadSessionAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维接口，只有配置中 admin=true 的 API Key 可以访问。
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final TransferTracker tracker;
    private final TransferLimiter limiter;
    private final QuotaService quotaService;
    private final DiskGuard diskGuard;
    private final StorageRegistry registry;
    private final FileStorageProperties properties;
    private final AdminRecordService adminRecordService;
    private final UploadSessionAdminService sessionAdminService;
    private final OrphanScanService orphanScanService;

    public AdminController(TransferTracker tracker, TransferLimiter limiter,
                           QuotaService quotaService, DiskGuard diskGuard,
                           StorageRegistry registry, FileStorageProperties properties,
                           AdminRecordService adminRecordService,
                           UploadSessionAdminService sessionAdminService,
                           OrphanScanService orphanScanService) {
        this.tracker = tracker;
        this.limiter = limiter;
        this.quotaService = quotaService;
        this.diskGuard = diskGuard;
        this.registry = registry;
        this.properties = properties;
        this.adminRecordService = adminRecordService;
        this.sessionAdminService = sessionAdminService;
        this.orphanScanService = orphanScanService;
    }

    /**
     * 配额与水位总览。
     *
     * @param subject 可选，指定主体查看它的用量；不传则看调用方自己
     */
    @GetMapping("/quota")
    public ApiResult<Map<String, Object>> quota(
            @RequestParam(value = "subject", required = false) String subject,
            HttpServletRequest request) {
        requireAdmin(request);
        QuotaService.Snapshot snapshot = subject == null || subject.isBlank()
                ? quotaService.snapshot()
                : quotaService.snapshot(subject);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("subject", snapshot.subject());
        data.put("subjectUsed", snapshot.subjectUsed());
        data.put("subjectLimit", snapshot.subjectLimit());
        data.put("globalUsed", snapshot.globalUsed());
        data.put("globalLimit", snapshot.globalLimit());
        data.put("reservedBytes", snapshot.reservedBytes());
        data.put("remainingBytes", snapshot.remainingBytes());
        data.put("unlimited", snapshot.unlimited());
        data.put("quotaEnabled", properties.getQuota().isEnabled());
        data.put("diskEnabled", properties.getDisk().isEnabled());

        Map<String, Object> volumes = new LinkedHashMap<>();
        for (StorageRegistry.RootEntry root : registry.all()) {
            DiskGuard.Usage usage = diskGuard.usageOf(root.realPath());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("level", diskGuard.level(root.realPath()).name());
            if (usage != null) {
                item.put("totalBytes", usage.total());
                item.put("usableBytes", usage.usable());
                item.put("usedPercent", Math.round(usage.usedRatio() * 1000) / 10.0);
            }
            volumes.put(root.id(), item);
        }
        data.put("disk", volumes);
        return ApiResult.ok(data);
    }

    /**
     * 正在进行的传输：明细 + 按来源地址汇总。
     *
     * <p>带宽占用是每秒采样的瞬时值，不是平均值——运维要看的是「此刻谁在吃带宽」。</p>
     */
    @GetMapping("/transfers")
    public ApiResult<Map<String, Object>> transfers(HttpServletRequest request) {
        requireAdmin(request);
        List<TransferTracker.Snapshot> snapshots = tracker.snapshot();

        List<Map<String, Object>> rows = new ArrayList<>(snapshots.size());
        Map<String, Agg> aggregates = new LinkedHashMap<>();
        long totalSpeed = 0;
        long totalBytes = 0;
        long runningCount = 0;
        for (TransferTracker.Snapshot snapshot : snapshots) {
            long speed = Math.max(0, snapshot.speedBps());
            totalSpeed += speed;
            totalBytes += snapshot.bytes();
            if (snapshot.running()) {
                runningCount++;
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", snapshot.id());
            row.put("kind", snapshot.kind());
            row.put("uploadId", snapshot.uploadId());
            row.put("path", snapshot.relPath());
            row.put("ip", snapshot.ip());
            row.put("principal", snapshot.principal());
            row.put("bytes", snapshot.bytes());
            row.put("speedBps", speed);
            row.put("speed", formatSpeed(speed));
            // 分片之间客户端要算哈希、等响应，这一瞬间没有在途请求，但任务没结束
            row.put("running", snapshot.running());
            row.put("idleSeconds", Math.max(0, snapshot.idleMillis() / 1000));
            row.put("startedAt", TS.format(java.time.Instant.ofEpochMilli(snapshot.startedAt())
                    .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()));
            rows.add(row);

            aggregates.computeIfAbsent(snapshot.ip() == null ? "" : snapshot.ip(), key -> new Agg())
                    .add(snapshot.principal(), snapshot.uploadId(), speed, snapshot.bytes());
        }

        List<Map<String, Object>> byIp = new ArrayList<>(aggregates.size());
        aggregates.forEach((ip, agg) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("ip", ip);
            item.put("principal", agg.principal);
            item.put("tasks", agg.tasks.size());
            item.put("speedBps", agg.speed);
            item.put("speed", formatSpeed(agg.speed));
            item.put("bytes", agg.bytes);
            item.put("uploadLimit", formatSpeed(limiter.uploadRateOf(ip)));
            item.put("downloadLimit", formatSpeed(limiter.downloadRateOf(ip)));
            item.put("maxActiveUploads", limiter.maxActiveOf(ip));
            byIp.add(item);
        });
        byIp.sort((a, b) -> Long.compare((long) b.get("speedBps"), (long) a.get("speedBps")));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("generatedAt", TS.format(LocalDateTime.now()));
        // activeCount 是此刻真有请求在途的任务数；taskCount 把分片间隙里的任务也算上，列表按它判断空
        data.put("activeCount", runningCount);
        data.put("taskCount", snapshots.size());
        data.put("idleCount", Math.max(0, snapshots.size() - runningCount));
        data.put("totalSpeedBps", totalSpeed);
        data.put("totalSpeed", formatSpeed(totalSpeed));
        data.put("totalBytes", totalBytes);
        data.put("transfers", rows);
        data.put("byIp", byIp);
        return ApiResult.ok(data);
    }

    /**
     * 分页查文件记录（{@code t_file_record}）。
     *
     * <p>运维要看的是「库里到底有什么、属于谁、从哪来」，所以带上 clientIp / ownerSubject / source；
     * {@code status=1} 就是回收站里的那部分。</p>
     *
     * @param rootId  安全目录 id，空表示全部
     * @param status  0 在用 / 1 回收站，空表示全部
     * @param keyword 匹配相对路径、原始文件名或完整 fileId
     * @param page    页码，从 0 开始
     * @param size    每页条数，上限 100
     */
    @GetMapping("/records")
    public ApiResult<Map<String, Object>> records(
            @RequestParam(value = "rootId", required = false) String rootId,
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            HttpServletRequest request) {
        requireAdmin(request);
        PageView<RecordView> records = adminRecordService.searchFiles(rootId, status, keyword, page, size);
        long[] counts = adminRecordService.statusCounts();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("page", records);
        data.put("activeCount", counts[0]);
        data.put("recycledCount", counts[1]);
        return ApiResult.ok(data);
    }

    /**
     * 分页查上传会话（{@code t_upload_session}）。
     *
     * <p>存在的理由：分片上传在 init 时就预分配了等于整个文件大小的临时文件，用户关掉标签页之后
     * 它既不在文件列表里、也不在回收站里，控制台上看不见，只能等空闲超时（默认 72 小时）回收。
     * 这个接口把「谁占着多少空间、多久没动了」摆出来，配合下面的取消接口可以立刻释放。</p>
     *
     * <p>返回的都是既进行中的会话：表里没有别的状态，传完 / 取消 / 回收都是直接删行。</p>
     *
     * @param rootId      安全目录 id，空表示全部
     * @param keyword     匹配相对路径、文件名或 uploadId
     * @param idleMinutes 只看空闲超过这么多分钟的会话，空表示不按空闲过滤
     * @param page        页码，从 0 开始
     * @param size        每页条数，上限 100
     */
    @GetMapping("/sessions")
    public ApiResult<SessionPageView> sessions(
            @RequestParam(value = "rootId", required = false) String rootId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "idleMinutes", required = false) Integer idleMinutes,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            HttpServletRequest request) {
        requireAdmin(request);
        return ApiResult.ok(sessionAdminService.search(rootId, keyword, idleMinutes, page, size));
    }

    /**
     * 取消一个上传会话，删掉它的临时文件与分片行。
     *
     * <p>会话已经不在了（刚传完、刚被清理任务收走）时返回 {@code cancelled=0, skipped=1}
     * 而不是报错，控制台刷新即可看到最新列表。</p>
     *
     * @param uploadId 会话 id
     */
    @DeleteMapping("/sessions/{uploadId}")
    public ApiResult<SessionCleanupResult> cancelSession(@PathVariable("uploadId") String uploadId,
                                                         HttpServletRequest request) {
        requireAdmin(request);
        request.setAttribute(AuditInterceptor.NOTE_ATTR, "控制台取消上传会话");
        return ApiResult.ok(sessionAdminService.cancel(uploadId));
    }

    /**
     * 批量取消空闲会话，一次把「关掉页面留下的失败任务」清干净。
     *
     * @param idleMinutes 空闲阈值（分钟）；<b>0 表示所有上传中的会话</b>，包括正在传的，慎用
     * @param rootId      只处理某个安全目录，空表示全部
     */
    @PostMapping("/sessions/cleanup")
    public ApiResult<SessionCleanupResult> cleanupSessions(
            @RequestParam(value = "idleMinutes", defaultValue = "30") int idleMinutes,
            @RequestParam(value = "rootId", required = false) String rootId,
            HttpServletRequest request) {
        requireAdmin(request);
        request.setAttribute(AuditInterceptor.NOTE_ATTR,
                "控制台批量取消空闲 " + idleMinutes + " 分钟以上的上传会话");
        return ApiResult.ok(sessionAdminService.cleanup(idleMinutes, rootId));
    }

    /**
     * 分页查审计日志（{@code t_audit_log}）。
     *
     * @param principal 主体（密钥名 / signed-link / anonymous）
     * @param action    动作类型，见 {@code AuditAction}
     * @param success   1 成功 / 0 失败
     * @param keyword   匹配 URI、相对路径或消息
     * @param from      起始日期（含当天），格式 yyyy-MM-dd
     * @param to        结束日期（含当天），格式 yyyy-MM-dd
     * @param page      页码，从 0 开始
     * @param size      每页条数，上限 100
     */
    @GetMapping("/audits")
    public ApiResult<PageView<AuditView>> audits(
            @RequestParam(value = "principal", required = false) String principal,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "success", required = false) Integer success,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            HttpServletRequest request) {
        requireAdmin(request);
        return ApiResult.ok(adminRecordService.searchAudits(principal, action, success, keyword, from, to, page, size));
    }

    /**
     * 重算某条记录的整文件哈希并标记为「已校验」，使其可以充当秒传源。
     *
     * <p>存在的意义：秒传只认服务端亲自算过的哈希，而升级前落库的记录都没有这个标记。
     * 与其把文件重传一遍，不如让服务端读一遍盘重算。</p>
     *
     * @param fileId 文件 id
     */
    @PostMapping("/records/{fileId}/verify")
    public ApiResult<RecordView> verifyRecord(@PathVariable("fileId") String fileId,
                                             HttpServletRequest request) {
        requireAdmin(request);
        return ApiResult.ok(adminRecordService.verify(fileId));
    }

    /**
     * 扫描失效文件记录：库里在、磁盘上已经没有文件的记录。
     *
     * <p>只读，不改任何数据。按 id 游标分批，一次最多扫 {@code limit} 条（夹在 100~5000），
     * 没扫完返回 {@code hasMore=true} 与 {@code nextCursor}，调用方带上继续扫。</p>
     *
     * <p>结果分三类：{@code missing}（文件不存在）与 {@code notFile}（路径上不是普通文件）
     * 可以清理；{@code unknown}（权限不足、网盘断连、安全目录已移除）<b>不参与清理</b>，
     * 只统计出来让人先修权限再扫。</p>
     *
     * @param rootId 只看某个安全目录，空表示全部
     * @param status 0 在用 / 1 回收站，空表示全部；控制台默认只传 0
     * @param cursor 游标，上一批返回的 nextCursor，首次不传
     * @param limit  单次扫描条数
     * @return 扫描结果
     */
    @PostMapping("/records/orphans")
    public ApiResult<OrphanScanService.ScanResult> scanOrphans(
            @RequestParam(value = "rootId", required = false) String rootId,
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "cursor", required = false) Long cursor,
            @RequestParam(value = "limit", defaultValue = "2000") int limit,
            HttpServletRequest request) {
        requireAdmin(request);
        return ApiResult.ok(orphanScanService.scan(rootId, status, cursor, limit));
    }

    /**
     * 清理失效文件记录。只删 {@code t_file_record} 的行，磁盘上没有文件可删。
     *
     * <p>两种模式，二选一：</p>
     * <ul>
     *   <li>传 {@code fileIds}：删指定的这些记录，用于界面勾选；</li>
     *   <li>传 {@code all=true} + {@code confirm=true}：服务端按 {@code rootId/status} 重新扫一遍，
     *       把判定为失效的删掉，用于「一键清理」。{@code confirm} 是防止脚本误调的硬门槛。</li>
     * </ul>
     *
     * <p>清理后配额账本会立刻重算（账本是按记录求和的），所以响应里的 {@code freedBytes}
     * 就是界面上会少掉的「已用」字节数。</p>
     *
     * @param body    清理请求
     * @param request 请求
     * @return 清理结果
     */
    @PostMapping("/records/orphans/purge")
    public ApiResult<OrphanScanService.PurgeResult> purgeOrphans(
            @RequestBody(required = false) OrphanPurgeRequest body,
            HttpServletRequest request) {
        requireAdmin(request);
        if (body == null) {
            throw new BizException(40005, "请求体不能为空：fileIds 与 all 二选一");
        }
        OrphanScanService.PurgeResult result;
        if (Boolean.TRUE.equals(body.all())) {
            if (!Boolean.TRUE.equals(body.confirm())) {
                throw new BizException(40027, "按条件清理需要显式确认：请传 confirm=true");
            }
            // 默认只清「在用」的记录：回收站里的记录迟早会被定时清理掉，
            // 提前删行会让用户失去「恢复」的机会
            Integer status = body.status() == null ? 0 : body.status();
            result = orphanScanService.purgeByCondition(body.rootId(), status);
            request.setAttribute(AuditInterceptor.NOTE_ATTR,
                    "按条件清理失效记录 " + result.deleted() + " 条，跳过无法判断 "
                            + result.unknownSkipped() + " 条");
        } else {
            result = orphanScanService.purge(body.fileIds());
            request.setAttribute(AuditInterceptor.NOTE_ATTR,
                    "按 id 清理失效记录 " + result.deleted() + " 条，释放账本 " + result.freedBytes() + " 字节");
        }
        return ApiResult.ok(result);
    }

    /**
     * 清理请求体。
     *
     * @param fileIds 显式要删除的 fileId 列表（与 all 二选一，单次最多 1000 个）
     * @param all     true 表示按条件由服务端重新扫描并清理
     * @param rootId  条件清理的范围，空表示全部
     * @param status  条件清理的状态过滤，空时按 0（在用）
     * @param confirm all=true 时必须为 true
     */
    public record OrphanPurgeRequest(List<String> fileIds, Boolean all, String rootId,
                                     Integer status, Boolean confirm) {
    }

    private void requireAdmin(HttpServletRequest request) {
        AuthContext.Principal principal = AuthContext.of(request);
        if (!principal.admin()) {
            throw new BizException(40302, "该接口仅管理员可用，当前身份: " + principal.name());
        }
    }

    private String formatSpeed(long bytesPerSecond) {
        if (bytesPerSecond <= 0) {
            return "不限";
        }
        double value = bytesPerSecond;
        String[] units = {"B/s", "KB/s", "MB/s", "GB/s"};
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format("%.2f %s", value, units[unit]);
    }

    /** 按来源地址的实时汇总 */
    private static final class Agg {
        private String principal;
        private final java.util.Set<String> tasks = new java.util.HashSet<>();
        private long speed;
        private long bytes;

        private void add(String principalName, String uploadId, long speedBps, long transferred) {
            if (this.principal == null) {
                this.principal = principalName;
            }
            this.tasks.add(uploadId != null ? "upload:" + uploadId : principalName + ":" + tasks.size());
            this.speed += speedBps;
            this.bytes += transferred;
        }
    }
}

