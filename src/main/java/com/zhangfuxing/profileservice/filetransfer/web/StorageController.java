package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.dto.NodeView;
import com.zhangfuxing.profileservice.filetransfer.dto.QuotaView;
import com.zhangfuxing.profileservice.filetransfer.dto.RootView;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import com.zhangfuxing.profileservice.filetransfer.storage.DiskGuard;
import com.zhangfuxing.profileservice.filetransfer.storage.PathGuard;
import com.zhangfuxing.profileservice.filetransfer.storage.PathLocks;
import com.zhangfuxing.profileservice.filetransfer.storage.QuotaService;
import com.zhangfuxing.profileservice.filetransfer.storage.StorageRegistry;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 安全目录查询接口：客户端据此列出可选项并浏览已有结构。
 */
@RestController
@RequestMapping("/api/v1/storage")
public class StorageController {

    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));

    /** 记录状态：0 在用，1 在回收站 */
    private static final Integer STATUS_ACTIVE = 0;
    private static final Integer STATUS_RECYCLED = 1;

    private final StorageRegistry registry;
    private final PathGuard pathGuard;
    private final QuotaService quotaService;
    private final DiskGuard diskGuard;
    private final FileRecordRepository fileRecordRepository;
    private final PathLocks locks;

    public StorageController(StorageRegistry registry, PathGuard pathGuard,
                             QuotaService quotaService, DiskGuard diskGuard,
                             FileRecordRepository fileRecordRepository, PathLocks locks) {
        this.registry = registry;
        this.pathGuard = pathGuard;
        this.quotaService = quotaService;
        this.diskGuard = diskGuard;
        this.fileRecordRepository = fileRecordRepository;
        this.locks = locks;
    }

    /** 所有调用方可见的安全目录列表 */
    @GetMapping("/roots")
    public ApiResult<List<RootView>> roots() {
        List<RootView> views = new ArrayList<>();
        for (StorageRegistry.RootEntry entry : registry.all()) {
            views.add(new RootView(entry.id(), entry.name(), new ArrayList<>(entry.allowedExt())));
        }
        return ApiResult.ok(views);
    }

    /** 浏览某个安全目录下的直接子项，path 为相对路径，空表示根 */
    @GetMapping("/roots/{rootId}/tree")
    public ApiResult<List<NodeView>> tree(@PathVariable String rootId,
                                          @RequestParam(defaultValue = "") String path) {
        StorageRegistry.RootEntry root = registry.require(rootId);
        Path dir = pathGuard.resolve(rootId, path);
        if (!Files.isDirectory(dir)) {
            throw new BizException(40008, "不是目录: " + path);
        }
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> children = stream.toList();
            // 一次查出本目录所有文件记录（在用 + 回收站），避免按文件逐个查库。
            // 逐个查库就是 N+1：一个上万文件的目录会打出上万个查询。
            DirRecords records = recordsOf(root, children);
            List<NodeView> nodes = children.stream()
                    .filter(p -> visible(root, p, records))
                    .map(p -> toView(root, p, records.activeIds()))
                    .sorted(Comparator.comparing(NodeView::directory).reversed()
                            .thenComparing(NodeView::name, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            return ApiResult.ok(nodes);
        } catch (IOException e) {
            throw new BizException(50007, "目录读取失败: " + e.getMessage());
        }
    }

    /** 创建空目录，用于目录上传时保留没有文件的层级 */
    @PostMapping("/roots/{rootId}/mkdir")
    public ApiResult<String> mkdir(@PathVariable String rootId, @RequestParam String path) {
        StorageRegistry.RootEntry root = registry.require(rootId);
        Path dir = pathGuard.resolve(rootId, path);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BizException(50012, "目录创建失败: " + e.getMessage());
        }
        return ApiResult.ok(root.realPath().relativize(dir).toString().replace('\\', '/'));
    }

    /**
     * 删除空目录。
     *
     * <p><b>只删空目录，不递归。</b>递归删目录等于一条命令抹掉几百 GB，而且目录不进回收站，
     * 手滑一次没有任何补救余地。所以这里反过来：目录里还有东西就拒绝，让调用方自己先把内容删干净——
     * 这一步顺便让人看清自己删的到底是什么。</p>
     *
     * <p>加目录锁是因为「判断空」和「删除」之间可能有上传正在往里落文件，
     * 抢在同一目录上串行化，才不会出现判空之后又冒出一个文件、结果抛 {@code DirectoryNotEmpty}。</p>
     *
     * @param rootId 安全目录 id
     * @param path   要删除的相对路径，不能为空（安全目录本身不许删）
     */
    @DeleteMapping("/roots/{rootId}/rmdir")
    public ApiResult<String> rmdir(@PathVariable String rootId, @RequestParam String path) {
        StorageRegistry.RootEntry root = registry.require(rootId);
        String normalized = PathGuard.normalizeRelative(path);
        if (normalized.isEmpty()) {
            throw new BizException(40005, "不能删除安全目录本身: " + rootId);
        }
        Path dir = pathGuard.resolve(rootId, normalized);
        if (!Files.isDirectory(dir)) {
            throw new BizException(40405, "目录不存在: " + normalized);
        }
        return locks.withLock(dir.getParent(), () -> {
            assertEmpty(dir, normalized);
            try {
                Files.delete(dir);
            } catch (DirectoryNotEmptyException e) {
                // 判空到删除之间又被写入了：宁可报错也不递归删
                throw new BizException(40911, "目录里刚出现新内容，刷新后再试: " + normalized);
            } catch (IOException e) {
                throw new BizException(50013, "目录删除失败: " + e.getMessage());
            }
            return ApiResult.ok(normalized);
        });
    }

    /**
     * 目录必须为空，否则拒绝删除。
     *
     * @param dir        目录
     * @param normalized 相对路径，用于报错信息
     */
    private void assertEmpty(Path dir, String normalized) {
        try (Stream<Path> children = Files.list(dir)) {
            if (children.findAny().isPresent()) {
                throw new BizException(40910, "目录不为空，请先删除里面的内容: " + normalized);
            }
        } catch (IOException e) {
            throw new BizException(50013, "目录读取失败: " + e.getMessage());
        }
    }

    /**
     * 查自己还能传多少。
     *
     * <p>客户端在传大文件前先问一次，比传到一半被 42901 打断体验好得多。
     * 返回值同时给配额与磁盘两个口径，任何一个先满都会被拒。</p>
     */
    @GetMapping("/quota")
    public ApiResult<QuotaView> quota() {
        QuotaService.Snapshot snapshot = quotaService.snapshot();
        Map<String, Object> disk = new LinkedHashMap<>();
        for (StorageRegistry.RootEntry root : registry.all()) {
            DiskGuard.Usage usage = diskGuard.usageOf(root.realPath());
            if (usage == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("totalBytes", usage.total());
            item.put("usableBytes", usage.usable());
            item.put("level", diskGuard.level(root.realPath()).name());
            disk.put(root.id(), item);
        }
        return ApiResult.ok(new QuotaView(snapshot.subject(), snapshot.subjectUsed(),
                snapshot.subjectLimit(), snapshot.globalUsed(), snapshot.globalLimit(),
                snapshot.reservedBytes(), snapshot.remainingBytes(), snapshot.unlimited(), disk));
    }

    /**
     * 批量取本目录下文件的记录，分为「在用」与「回收站」两类。
     *
     * <p>只查 {@code status=0/1}：查不到很正常——目录是新拷进来的，或者文件是运维手工放上去的，
     * 这种条目在页面上只读。但「查不到记录」和「记录在回收站」是两件事，不能混着处理。</p>
     *
     * @param root     安全目录
     * @param children 目录下的直接子项
     */
    private DirRecords recordsOf(StorageRegistry.RootEntry root, List<Path> children) {
        List<String> relPaths = children.stream()
                .filter(Files::isRegularFile)
                .map(p -> relOf(root, p))
                .toList();
        if (relPaths.isEmpty()) {
            return new DirRecords(Map.of(), Set.of());
        }
        Map<String, String> activeIds = new HashMap<>();
        Set<String> recycled = new HashSet<>();
        for (FileRecord record : fileRecordRepository
                .findByRootIdAndStatusInAndRelPathIn(root.id(), List.of(STATUS_ACTIVE, STATUS_RECYCLED), relPaths)) {
            if (STATUS_RECYCLED.equals(record.getStatus())) {
                recycled.add(record.getRelPath());
            } else {
                activeIds.put(record.getRelPath(), record.getFileId());
            }
        }
        return new DirRecords(activeIds, recycled);
    }

    /**
     * 目录浏览只展示在用的文件：删进回收站的文件磁盘上还在，但列表里要消失，
     * 否则「删掉了」这件事在页面上看不出来，用户还得靠「无记录」去猜。
     *
     * <p>同一个路径若同时存在在用记录（覆盖上传后又被删、再传）就按在用处理，
     * 避免一条历史删除记录把当前文件藏起来。目录本身不进回收站，永远显示。</p>
     */
    private boolean visible(StorageRegistry.RootEntry root, Path p, DirRecords records) {
        if (Files.isDirectory(p)) {
            return true;
        }
        String rel = relOf(root, p);
        return !records.recycledPaths().contains(rel) || records.activeIds().containsKey(rel);
    }

    private String relOf(StorageRegistry.RootEntry root, Path p) {
        return root.realPath().relativize(p).toString().replace('\\', '/');
    }

    private NodeView toView(StorageRegistry.RootEntry root, Path p, Map<String, String> idByPath) {
        String rel = relOf(root, p);
        boolean isDir = Files.isDirectory(p);
        long size = 0;
        String modified = "";
        try {
            if (!isDir) {
                size = Files.size(p);
            }
            modified = TS.format(Instant.ofEpochMilli(Files.getLastModifiedTime(p).toMillis()));
        } catch (IOException ignored) {
            // 文件可能刚被其他进程删除，忽略即可
        }
        return new NodeView(p.getFileName().toString(), rel, isDir, size, modified,
                isDir ? null : idByPath.get(rel));
    }

    /** 一个目录下的记录索引：在用记录的 fileId，以及哪些路径躺在回收站里 */
    private record DirRecords(Map<String, String> activeIds, Set<String> recycledPaths) {
    }
}
