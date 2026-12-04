package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.dto.AuditView;
import com.zhangfuxing.profileservice.filetransfer.dto.PageView;
import com.zhangfuxing.profileservice.filetransfer.dto.RecordView;
import com.zhangfuxing.profileservice.filetransfer.entity.AuditLog;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.AuditLogRepository;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 库内记录的查询服务：给运维页看「库里到底有什么」。
 *
 * <p>两个取舍：</p>
 * <ul>
 *   <li><b>用 Specification 拼条件，不写 {@code :param is null} 的 JPQL</b>——后者在 PostgreSQL
 *       一类数据库上会因为参数类型推断不出来而报错，本项目要求 SQLite/H2/MySQL/金仓都能跑；</li>
 *   <li><b>分页强制上限</b>：来人传 {@code size=100000} 就把整库拉进内存了，这里统一夹在 1~100。</li>
 * </ul>
 *
 * @author kingshine
 */
@Service
public class AdminRecordService {

    /** 单页最大条数，防止一次拉全表 */
    private static final int MAX_PAGE_SIZE = 100;

    private final FileRecordRepository fileRecordRepository;
    private final AuditLogRepository auditLogRepository;
    private final PathGuard pathGuard;
    private final FileRecordService fileRecordService;
    private final HashBackfillService hashBackfill;
    private final FileStorageProperties properties;

    public AdminRecordService(FileRecordRepository fileRecordRepository, AuditLogRepository auditLogRepository,
                              PathGuard pathGuard, FileRecordService fileRecordService,
                              HashBackfillService hashBackfill, FileStorageProperties properties) {
        this.fileRecordRepository = fileRecordRepository;
        this.auditLogRepository = auditLogRepository;
        this.pathGuard = pathGuard;
        this.fileRecordService = fileRecordService;
        this.hashBackfill = hashBackfill;
        this.properties = properties;
    }

    /**
     * 分页查文件记录。
     *
     * @param rootId  安全目录 id，空表示全部
     * @param status  0 在用 / 1 回收站，null 表示全部
     * @param keyword 关键字，匹配相对路径、原始文件名或完整 fileId
     * @param page    页码，从 0 开始
     * @param size    每页条数
     * @return 分页视图
     */
    public PageView<RecordView> searchFiles(String rootId, Integer status, String keyword, int page, int size) {
        String kw = trimToNull(keyword);
        Specification<FileRecord> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (StringUtils.hasText(rootId)) {
                predicates.add(cb.equal(root.get("rootId"), rootId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (kw != null) {
                String like = "%" + kw.toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("relPath")), like),
                        cb.like(cb.lower(root.get("originalName")), like),
                        cb.equal(root.get("fileId"), kw)));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return PageView.of(
                fileRecordRepository.findAll(spec, pageable(page, size, Sort.by(Sort.Direction.DESC, "id"))),
                RecordView::of);
    }

    /**
     * 分页查审计日志。
     *
     * @param principal 主体，空表示全部
     * @param action    动作类型，空表示全部
     * @param success   1 成功 / 0 失败，null 表示全部
     * @param keyword   关键字，匹配 URI、相对路径或消息
     * @param fromDate  起始日期（含当天 00:00:00），null 表示不限
     * @param toDate    结束日期（含当天 23:59:59），null 表示不限
     * @param page      页码
     * @param size      每页条数
     * @return 分页视图
     */
    public PageView<AuditView> searchAudits(String principal, String action, Integer success, String keyword,
                                           LocalDate fromDate, LocalDate toDate, int page, int size) {
        String actionValue = trimToNull(action);
        String principalValue = trimToNull(principal);
        String kw = trimToNull(keyword);
        LocalDateTime from = fromDate == null ? null : fromDate.atStartOfDay();
        LocalDateTime to = toDate == null ? null : toDate.plusDays(1).atStartOfDay();

        Specification<AuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (principalValue != null) {
                predicates.add(cb.equal(root.get("principal"), principalValue));
            }
            if (actionValue != null) {
                predicates.add(cb.equal(root.get("action"), actionValue));
            }
            if (success != null) {
                predicates.add(cb.equal(root.get("success"), success));
            }
            if (kw != null) {
                String like = "%" + kw.toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("uri")), like),
                        cb.like(cb.lower(root.get("relPath")), like),
                        cb.like(cb.lower(root.get("message")), like)));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createTime"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThan(root.get("createTime"), to));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return PageView.of(
                auditLogRepository.findAll(spec, pageable(page, size, Sort.by(Sort.Direction.DESC, "id"))),
                AuditView::of);
    }

    /**
     * 文件记录概览：在用与回收站各多少条。运维页面顶部展示，省得再点一次筛选。
     *
     * @return { active, recycled }
     */
    public long[] statusCounts() {
        return new long[]{fileRecordRepository.countByStatus(0), fileRecordRepository.countByStatus(1)};
    }

    /**
     * 重算某条记录的整文件哈希并标为「已校验」，使其可以充当秒传源。
     *
     * <p>升级前落库的记录都没有校验标记，要么重传一次，要么在这里重算一次——
     * 差别只是「读一遍盘」和「重传一遍」。</p>
     *
     * <p>体积超过 {@code huge.verify-max-sync-size}（默认 256MB）时不在这里硬算：
     * 整文件顺序读几十秒会让请求超时，改为丢进后台补算线程池，接口立刻返回，
     * 记录随后由后台线程改成已校验，返回体里 {@code verifyQueued=true}。</p>
     *
     * @param fileId 文件 id
     * @return 校验后的记录视图；转入后台时为当前快照
     */
    public RecordView verify(String fileId) {
        FileRecord record = fileRecordRepository.findByFileId(fileId)
                .orElseThrow(() -> new BizException(40401, "文件记录不存在: " + fileId));
        Path real = pathGuard.resolve(record.getRootId(), record.getRelPath());
        if (!Files.isRegularFile(real)) {
            throw new BizException(40404, "文件已不在磁盘上，无法校验: " + record.getRelPath());
        }
        long limit = syncLimitBytes();
        long size = record.getFileSize() == null ? 0L : record.getFileSize();
        if (limit > 0 && size > limit) {
            // 注意：排队失败会抛 50301，让前端明确「队列满」而不是干等
            hashBackfill.submitVerify(fileId, record.getRootId(), record.getRelPath());
            return RecordView.of(record, true);
        }
        return RecordView.of(fileRecordService.verifyDigest(record, real));
    }

    /** 同步重算的体积上限，0 表示不限 */
    private long syncLimitBytes() {
        return properties.getHuge().getVerifyMaxSyncSize() == null
                ? 0L
                : properties.getHuge().getVerifyMaxSyncSize().toBytes();
    }

    private PageRequest pageable(int page, int size, Sort sort) {
        return PageRequest.of(Math.max(0, page), Math.min(Math.max(1, size), MAX_PAGE_SIZE), sort);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
