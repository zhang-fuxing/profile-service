package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 失效文件记录的扫描与清理。
 *
 * <p>记录会与磁盘漂移：运维在磁盘上直接 {@code rm} 清空间、挂载盘掉线或换盘、安全目录改到新路径、
 * 物理清除时磁盘删成功但数据库提交失败。这些记录在库里仍然 {@code status=0}，
 * 于是同时产生两个坏结果——列表里显示一个打不开的文件，配额账本里还虚占着它的字节数
 * （{@link QuotaService#globalUsed()} 是把 {@code t_file_record} 的 {@code file_size} 求和）。</p>
 *
 * <p>判定分四种，只有两种允许删除：</p>
 * <ul>
 *   <li>{@code MISSING}：路径解析成功但文件不存在，可清理；</li>
 *   <li>{@code NOT_FILE}：路径上是个目录或其它非普通文件，可清理；</li>
 *   <li>{@code VALID}：普通文件，不动；</li>
 *   <li>{@code UNKNOWN}：路径解析失败（安全目录已从配置移除、路径越界）或
 *       读取属性被拒（权限、网络盘 IO 错误），<b>一律不删</b>。</li>
 * </ul>
 *
 * <p>{@code UNKNOWN} 单独归类是这个功能的安全底线：{@link Files#isRegularFile} 把「没有权限」
 * 和「不存在」都返回 false，直接拿来当清理依据，一次权限故障就能让全库记录看起来都失效。
 * 这类记录只统计、不参与删除，让运维先修权限再扫一次。</p>
 *
 * <p>批量策略是 keyset 游标（{@code id > cursor order by id}），与
 * {@link RecycleService#purgeAll()} 同一套写法：不用 OFFSET，翻到第几页都是同一个执行计划。
 * 单次请求有扫描条数上限，扫不完返回 {@code hasMore} 与 {@code nextCursor}，由调用方接着扫，
 * 不引入后台任务——{@code stat} 是微秒级操作，几千条在几百毫秒内完成。</p>
 *
 * @author kingshine
 */
@Slf4j
@Service
public class OrphanScanService {

    /** 单批从库里取的条数 */
    private static final int BATCH = 500;
    /** 单次扫描的下限：太小的 limit 会让前端为几千条记录发上百次请求 */
    private static final int MIN_LIMIT = 100;
    /** 单次扫描上限：五千次 stat 已足够，再大就要考虑超时 */
    private static final int MAX_LIMIT = 5000;
    /** 单次「按条件清理」最多扫多少条，超出的留给下一次点击 */
    private static final int MAX_PURGE_SCAN = 10000;
    /** 一次请求最多直接删多少个指定 fileId */
    private static final int MAX_PURGE_IDS = 1000;
    /** 响应里最多回传多少条明细，避免一次扫出几千条失效记录把响应体撑爆 */
    private static final int SAMPLE = 200;

    private final FileRecordRepository repository;
    private final PathGuard pathGuard;
    private final QuotaService quota;

    public OrphanScanService(FileRecordRepository repository, PathGuard pathGuard, QuotaService quota) {
        this.repository = repository;
        this.pathGuard = pathGuard;
        this.quota = quota;
    }

    /** 判定结果 */
    enum Kind {
        /** 普通文件，记录有效 */
        VALID,
        /** 文件不存在，记录失效 */
        MISSING,
        /** 路径上不是普通文件（目录、设备等），记录失效 */
        NOT_FILE,
        /** 无法判断（权限、IO、路径解析失败），不参与清理 */
        UNKNOWN
    }

    /** 单条判定：类型 + 给运维看的原因 */
    record Verdict(Kind kind, String reason) {
    }

    /**
     * 一条失效记录的最小信息集。
     *
     * @param fileId       业务 id
     * @param rootId       安全目录
     * @param relPath      相对路径
     * @param fileSize     记录里登记的大小，用于估算虚占的配额
     * @param ownerSubject 计量主体
     * @param status       0 在用 / 1 回收站
     * @param reason       判定原因，直接展示给运维
     */
    public record OrphanItem(String fileId, String rootId, String relPath, long fileSize,
                             String ownerSubject, Integer status, String reason) {
    }

    /**
     * 一次扫描的结果。
     *
     * @param scanned      本次扫描了多少条记录（不是命中数）
     * @param missingCount 其中文件不存在的条数
     * @param notFileCount 其中不是普通文件的条数
     * @param unknownCount 无法判断、已跳过的条数
     * @param orphanBytes  可清理记录登记的总字节数，即清理后能释放的账本占用
     * @param items        明细样本，最多 {@value #SAMPLE} 条
     * @param truncated    明细是否被截断（计数仍然准确）
     * @param hasMore      是否还有未扫完的记录
     * @param nextCursor   下一次扫描的游标，{@code hasMore=false} 时为 null
     */
    public record ScanResult(int scanned, int missingCount, int notFileCount, int unknownCount,
                             long orphanBytes, List<OrphanItem> items, boolean truncated,
                             boolean hasMore, Long nextCursor) {
    }

    /**
     * 清理结果。
     *
     * @param deleted       实际删除的记录行数
     * @param missingCount  其中因文件不存在删除的条数
     * @param notFileCount  其中因不是普通文件删除的条数
     * @param unknownSkipped 因无法判断而跳过的条数，这些记录仍然保留
     * @param freedBytes    释放的账本字节数
     * @param hasMore       是否还有未处理的记录（达到单次上限）
     */
    public record PurgeResult(int deleted, int missingCount, int notFileCount, int unknownSkipped,
                              long freedBytes, boolean hasMore) {
    }

    /**
     * 扫描一批记录，只读、不改任何数据。
     *
     * @param rootId 只看某个安全目录，null 表示全部
     * @param status 0 在用 / 1 回收站，null 表示全部（控制台默认只传 0）
     * @param cursor 游标，上一批返回的 {@code nextCursor}，首次传 null
     * @param limit  本次最多扫多少条，会被夹到 {@value #MIN_LIMIT}~{@value #MAX_LIMIT}
     * @return 扫描结果
     */
    public ScanResult scan(String rootId, Integer status, Long cursor, int limit) {
        int budget = Math.min(Math.max(limit, MIN_LIMIT), MAX_LIMIT);
        long from = cursor == null ? 0L : Math.max(0L, cursor);

        int scanned = 0;
        int missing = 0;
        int notFile = 0;
        int unknown = 0;
        long orphanBytes = 0L;
        List<OrphanItem> items = new ArrayList<>();
        boolean truncated = false;
        Long nextCursor = null;

        while (scanned < budget) {
            List<FileRecord> batch = fetch(rootId, status, from, Math.min(BATCH, budget - scanned));
            if (batch.isEmpty()) {
                break;
            }
            for (FileRecord record : batch) {
                from = record.getId();
                nextCursor = record.getId();
                scanned++;
                Verdict verdict = judge(record);
                switch (verdict.kind()) {
                    case MISSING -> missing++;
                    case NOT_FILE -> notFile++;
                    case UNKNOWN -> {
                        unknown++;
                        log.debug("跳过无法判断的记录 fileId={} path={}/{} : {}",
                                record.getFileId(), record.getRootId(), record.getRelPath(), verdict.reason());
                    }
                    case VALID -> {
                        // 有效记录不进明细
                    }
                }
                if (verdict.kind() == Kind.MISSING || verdict.kind() == Kind.NOT_FILE) {
                    orphanBytes += sizeOf(record);
                    if (items.size() < SAMPLE) {
                        items.add(toItem(record, verdict.reason()));
                    } else {
                        truncated = true;
                    }
                }
            }
        }
        // 扫满预算就假定后面还有：真到末尾时下一次会返回空结果，成本只有一次空查询
        boolean hasMore = scanned >= budget;
        return new ScanResult(scanned, missing, notFile, unknown, orphanBytes, items, truncated,
                hasMore, hasMore ? nextCursor : null);
    }

    /**
     * 按显式给出的 fileId 清理。用于界面勾选后删除。
     *
     * @param fileIds 文件 id 列表，最多 {@value #MAX_PURGE_IDS} 个
     * @return 清理结果
     */
    @Transactional
    public PurgeResult purge(Collection<String> fileIds) {
        List<String> ids = normalize(fileIds);
        if (ids.isEmpty()) {
            throw new BizException(40005, "要清理的文件列表为空");
        }
        if (ids.size() > MAX_PURGE_IDS) {
            throw new BizException(40026, "单次最多清理 " + MAX_PURGE_IDS + " 条记录，请分批操作");
        }
        // 先查一遍，只为把「释放了多少账本」算准；顺手剔掉别人已经删掉的 id，避免 delete 白扫
        List<FileRecord> found = repository.findByFileIdIn(ids);
        long freed = found.stream().mapToLong(this::sizeOf).sum();
        int deleted = found.isEmpty() ? 0 : repository.deleteByFileIdIn(
                found.stream().map(FileRecord::getFileId).toList());
        if (deleted > 0) {
            // 账本是按记录求和的，删完必须打掉缓存，否则界面还显示旧的已用量
            quota.invalidate();
            log.info("清理失效文件记录 {} 条，释放账本 {} 字节", deleted, freed);
        }
        // missingCount / notFileCount 在这里恒为 0：按 id 删除不做分类判断，
        // 分类统计只对「按条件清理」有意义
        return new PurgeResult(deleted, 0, 0, 0, freed, false);
    }

    /**
     * 按条件清理：服务端自己重新扫一遍并删除，用于「一键清理本次扫描范围」。
     *
     * <p>为什么不让前端把扫描到的 fileId 全传回来：一次扫描最多命中几千条，
     * 明细又被 {@value #SAMPLE} 条上限截断，前端拼不出完整列表。这里按同一套判定重新走一遍，
     * 删除范围与扫描口径完全一致。</p>
     *
     * <p>不加 {@code @Transactional}：每批单独提交。一万条拆二十批，中途失败只损失一批，
     * 不会整批回滚——和清空回收站的处理方式一致。</p>
     *
     * @param rootId 只看某个安全目录，null 表示全部
     * @param status 状态过滤，控制台固定传 0
     * @return 清理结果，{@code hasMore=true} 表示达到单次上限、可以再点一次
     */
    public PurgeResult purgeByCondition(String rootId, Integer status) {
        long from = 0L;
        int scanned = 0;
        int deleted = 0;
        int missing = 0;
        int notFile = 0;
        int unknown = 0;
        long freed = 0L;
        List<String> pending = new ArrayList<>();

        while (scanned < MAX_PURGE_SCAN) {
            List<FileRecord> batch = fetch(rootId, status, from, Math.min(BATCH, MAX_PURGE_SCAN - scanned));
            if (batch.isEmpty()) {
                break;
            }
            for (FileRecord record : batch) {
                from = record.getId();
                scanned++;
                Verdict verdict = judge(record);
                if (verdict.kind() == Kind.UNKNOWN) {
                    unknown++;
                } else if (verdict.kind() == Kind.MISSING || verdict.kind() == Kind.NOT_FILE) {
                    pending.add(record.getFileId());
                    freed += sizeOf(record);
                    if (verdict.kind() == Kind.MISSING) {
                        missing++;
                    } else {
                        notFile++;
                    }
                }
            }
            if (!pending.isEmpty()) {
                deleted += repository.deleteByFileIdIn(pending);
                pending.clear();
            }
        }
        if (deleted > 0) {
            quota.invalidate();
            log.info("按条件清理失效文件记录 {} 条，跳过无法判断 {} 条", deleted, unknown);
        }
        // 扫满了上限就说明后面可能还有，交给调用方决定是否继续
        return new PurgeResult(deleted, missing, notFile, unknown, freed, scanned >= MAX_PURGE_SCAN);
    }

    /** 判定单条记录，任何异常都收敛成 UNKNOWN，绝不让一条坏记录打断整批扫描 */
    private Verdict judge(FileRecord record) {
        Path real;
        try {
            real = pathGuard.resolve(record.getRootId(), record.getRelPath());
        } catch (Exception e) {
            // 安全目录已从配置移除、路径越界、层级超限：记录本身没坏，是当前配置解析不了
            return new Verdict(Kind.UNKNOWN, "路径无法解析: " + e.getMessage());
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(real, BasicFileAttributes.class);
            if (attrs.isRegularFile()) {
                return new Verdict(Kind.VALID, "");
            }
            return new Verdict(Kind.NOT_FILE, attrs.isDirectory() ? "路径上是目录" : "不是普通文件");
        } catch (NoSuchFileException e) {
            return new Verdict(Kind.MISSING, "文件不存在");
        } catch (Exception e) {
            // 权限不足、网络盘断连、符号链接环路等：可能只是暂时读不到，不能当失效
            return new Verdict(Kind.UNKNOWN, "无法访问: " + e.getClass().getSimpleName());
        }
    }

    /** keyset 分页：id > cursor 按 id 升序，避免 OFFSET 越翻越慢 */
    private List<FileRecord> fetch(String rootId, Integer status, long from, int size) {
        Specification<FileRecord> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.greaterThan(root.get("id"), from));
            if (StringUtils.hasText(rootId)) {
                predicates.add(cb.equal(root.get("rootId"), rootId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return repository.findAll(spec, PageRequest.of(0, size, Sort.by(Sort.Direction.ASC, "id"))).getContent();
    }

    private OrphanItem toItem(FileRecord record, String reason) {
        return new OrphanItem(record.getFileId(), record.getRootId(), record.getRelPath(),
                sizeOf(record), record.getOwnerSubject(), record.getStatus(), reason);
    }

    private long sizeOf(FileRecord record) {
        return record.getFileSize() == null ? 0L : record.getFileSize();
    }

    /** 去重 + 剔除空值，保留顺序：删的时候按前端给的顺序更容易对照日志 */
    private List<String> normalize(Collection<String> fileIds) {
        Set<String> unique = new LinkedHashSet<>();
        if (fileIds != null) {
            for (String id : fileIds) {
                if (id != null && !id.isBlank()) {
                    unique.add(id.trim());
                }
            }
        }
        return new ArrayList<>(unique);
    }
}
