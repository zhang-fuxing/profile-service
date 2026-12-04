package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.dto.PageView;
import com.zhangfuxing.profileservice.filetransfer.dto.SessionCleanupResult;
import com.zhangfuxing.profileservice.filetransfer.dto.SessionPageView;
import com.zhangfuxing.profileservice.filetransfer.dto.UploadSessionView;
import com.zhangfuxing.profileservice.filetransfer.entity.UploadSession;
import com.zhangfuxing.profileservice.filetransfer.repository.UploadChunkRepository;
import com.zhangfuxing.profileservice.filetransfer.repository.UploadSessionRepository;

import jakarta.persistence.criteria.Predicate;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 上传会话的运维视图：看得见哪些会话占着临时文件，并能立刻取消。
 *
 * <p>为什么需要它：分片上传在 init 时就预分配了等于整个文件大小的 {@code .xxx.uploading}。
 * 用户关掉标签页或刷新，客户端不再发分片，但服务端并不知道「客户端死了」——只能靠空闲超时
 * （默认 72 小时）回收。在这之前，这块空间既不在文件列表里（没有 {@code t_file_record} 记录），
 * 也不在回收站里，控制台上完全看不到，只能等，或者手动去服务器上删文件。</p>
 *
 * <p>为什么不做得更"自动"：刷新页面时前端主动 cancel 看着更贴心，但会毁掉断点续传——
 * 传 200GB 传到一半不小心刷新，会话被取消就只能从头再来。所以这里只提供手动入口，
 * 让用户自己决定「这是断点，还是废了」。</p>
 */
@Slf4j
@Service
public class UploadSessionAdminService {

    /** 单页上限，和记录、审计保持一致 */
    private static final int MAX_PAGE_SIZE = 100;
    /** 列表默认的「空闲」判定阈值：30 分钟没有分片写入，基本可以认定客户端已经走了 */
    public static final int DEFAULT_STALE_MINUTES = 30;

    private final UploadSessionRepository sessions;
    private final UploadChunkRepository chunks;
    private final PathGuard pathGuard;

    public UploadSessionAdminService(UploadSessionRepository sessions, UploadChunkRepository chunks,
                                     PathGuard pathGuard) {
        this.sessions = sessions;
        this.chunks = chunks;
        this.pathGuard = pathGuard;
    }

    /**
     * 分页查会话，并顺带给出「在途多少、占多少、其中多少是僵尸」的汇总。
     *
     * <p>表里只有还在传的会话，所以没有状态可筛：进得来的一行必然在进行中。
     * 运维真正要分的是「活着」和「没人管了」，那由 {@code idleMinutes} 表达。</p>
     *
     * @param rootId      安全目录，空表示全部
     * @param keyword     匹配相对路径、文件名或 uploadId
     * @param idleMinutes 只看空闲超过这么多分钟的，null 或 0 表示不按空闲过滤
     * @param page        页码，从 0 开始
     * @param size        每页条数
     * @return 一页会话 + 汇总
     */
    @Transactional(readOnly = true)
    public SessionPageView search(String rootId, String keyword, Integer idleMinutes,
                                  int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        LocalDateTime now = LocalDateTime.now();
        int staleMinutes = idleMinutes == null || idleMinutes <= 0 ? DEFAULT_STALE_MINUTES : idleMinutes;

        Specification<UploadSession> spec = (root, query, cb) -> {
            List<Predicate> conditions = new ArrayList<>();
            conditions.add(cb.equal(root.get("status"), UploadSession.STATUS_UPLOADING));
            if (StringUtils.hasText(rootId)) {
                conditions.add(cb.equal(root.get("rootId"), rootId));
            }
            if (StringUtils.hasText(keyword)) {
                String like = "%" + keyword.trim().toLowerCase() + "%";
                conditions.add(cb.or(
                        cb.like(cb.lower(root.get("relPath")), like),
                        cb.like(cb.lower(root.get("fileName")), like),
                        cb.like(cb.lower(root.get("uploadId")), like)));
            }
            if (idleMinutes != null && idleMinutes > 0) {
                conditions.add(cb.lessThan(root.get("updateTime"), now.minusMinutes(idleMinutes)));
            }
            return conditions.isEmpty() ? cb.conjunction() : cb.and(conditions.toArray(new Predicate[0]));
        };

        // 最久没动静的排在前面：控制台默认视图就应该把僵尸会话顶到第一行
        Page<UploadSession> result = sessions.findAll(spec,
                PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.ASC, "updateTime")));
        PageView<UploadSessionView> view = PageView.of(result,
                session -> describe(session, now));

        Integer uploading = UploadSession.STATUS_UPLOADING;
        LocalDateTime staleBefore = now.minusMinutes(staleMinutes);
        // 汇总按临时文件实际大小累加，不用会话申报的 totalSize：init 时就按整文件预分配，
        // 但会话可能一片没传就断了（临时文件被手动删掉），按 totalSize 会把没占的空间也报成占用
        long inFlightBytes = 0L;
        long staleBytes = 0L;
        long staleCount = 0L;
        List<UploadSession> active = sessions.findTop2000ByStatusOrderByUpdateTimeAsc(uploading);
        for (UploadSession session : active) {
            long bytes = tempBytesOf(session);
            inFlightBytes += bytes;
            if (session.getUpdateTime() != null && session.getUpdateTime().isBefore(staleBefore)) {
                staleCount++;
                staleBytes += bytes;
            }
        }
        return new SessionPageView(view, active.size(), inFlightBytes,
                staleCount, staleBytes, staleMinutes);
    }

    /**
     * 取消一个会话：先把行抢着删掉，再删临时文件与分片行。
     *
     * <p>顺序不能反：先删文件的话，正在写分片的请求会拿到「文件不见了」这种不该出现的错误；
     * 先删行，分片写入下一次取会话就 40402，这时文件才是安全的。</p>
     *
     * <p>删行同时就是「抢占」：删到 1 行说明会话还活着、归我处理；删到 0 行说明它刚好
     * 被 complete 或清理任务收走了，按「已经结束」返回而不报错。</p>
     *
     * @param uploadId 会话 id
     * @return 取消结果；会话已经不在了时 cancelled=0、skipped=1
     */
    @Transactional
    public SessionCleanupResult cancel(String uploadId) {
        UploadSession session = sessions.findByUploadId(uploadId).orElse(null);
        if (session == null) {
            // 已经被 complete 或清理任务收走了：目标（别让它再占空间）已经达成，按跳过返回
            return new SessionCleanupResult(0, 1, 0L);
        }
        int claimed = sessions.deleteByUploadIdAndStatus(uploadId, UploadSession.STATUS_UPLOADING);
        if (claimed == 0) {
            return new SessionCleanupResult(0, 1, 0L);
        }
        long freed = deleteTempFile(session);
        chunks.deleteByUploadId(uploadId);
        log.info("控制台取消上传会话 {} -> {}，释放 {} 字节", uploadId, session.getRelPath(), freed);
        return new SessionCleanupResult(1, 0, freed);
    }

    /**
     * 批量取消「空闲超过 N 分钟」的会话。
     *
     * <p>{@code idleMinutes = 0} 表示不按空闲过滤——所有上传中的会话都会被取消，包括正在传的。
     * 这是「一键清空失败任务」需要的语义，但代价是可能误杀，所以控制台上必须二次确认。</p>
     *
     * @param idleMinutes 空闲阈值（分钟），0 表示全部
     * @param rootId      只处理某个安全目录，空表示全部
     * @return 批量结果
     */
    @Transactional
    public SessionCleanupResult cleanup(int idleMinutes, String rootId) {
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(Math.max(0, idleMinutes));
        // 单次最多 2000 个：控制台手动操作不会有这个量级，设上限只是防止一条 SQL 拉出整张表
        List<UploadSession> candidates = sessions
                .findTop2000ByStatusAndUpdateTimeBeforeOrderByUpdateTimeAsc(
                        UploadSession.STATUS_UPLOADING, deadline);

        int cancelled = 0;
        int skipped = 0;
        long freed = 0L;
        for (UploadSession session : candidates) {
            if (StringUtils.hasText(rootId) && !rootId.equals(session.getRootId())) {
                continue;
            }
            int claimed = sessions.deleteByIdAndStatusAndUpdateTimeBefore(session.getId(),
                    UploadSession.STATUS_UPLOADING, deadline);
            if (claimed == 0) {
                skipped++;
                continue;
            }
            freed += deleteTempFile(session);
            chunks.deleteByUploadId(session.getUploadId());
            cancelled++;
        }
        if (cancelled > 0) {
            log.info("控制台批量取消会话 {} 个（空闲阈值 {} 分钟），释放 {} 字节",
                    cancelled, idleMinutes, freed);
        }
        return new SessionCleanupResult(cancelled, skipped, freed);
    }

    /**
     * 拼出会话对应的临时文件路径，统计大小后删除。
     *
     * <p>删除失败只记日志不抛异常：会话状态已经是「已取消」，此时再让整个事务回滚会留下
     * 「状态没变、文件还在」的更糟状态。删不掉的文件由每天凌晨的孤儿扫描兜底。</p>
     *
     * @param session 会话
     * @return 实际释放的字节数；文件本来就不存在时为 0
     */
    private long deleteTempFile(UploadSession session) {
        Path temp;
        try {
            temp = pathGuard.resolve(session.getRootId(), session.getRelPath())
                    .getParent().resolve(session.getTempName());
        } catch (RuntimeException e) {
            log.warn("定位临时文件失败 {}: {}", session.getTempName(), e.getMessage());
            return 0L;
        }
        try {
            if (!Files.exists(temp)) {
                return 0L;
            }
            long size = Files.size(temp);
            Files.delete(temp);
            return size;
        } catch (IOException e) {
            log.warn("删除临时文件失败 {}: {}", temp, e.getMessage());
            return 0L;
        }
    }

    /**
     * 临时文件的实际落盘字节数；文件不存在或读不到按 0 算。
     *
     * <p>控制台顶部的「在途占用 / 僵尸占用」用它累加，而不是会话申报的 totalSize——
     * 预分配的文件可能已经被人手动删掉，报 totalSize 会虚高。</p>
     *
     * @param session 会话
     * @return 字节数
     */
    private long tempBytesOf(UploadSession session) {
        try {
            Path temp = pathGuard.resolve(session.getRootId(), session.getRelPath())
                    .getParent().resolve(session.getTempName());
            return Files.exists(temp) ? Files.size(temp) : 0L;
        } catch (RuntimeException | IOException e) {
            log.debug("统计临时文件大小失败 {}: {}", session.getTempName(), e.getMessage());
            return 0L;
        }
    }

    private UploadSessionView describe(UploadSession session, LocalDateTime now) {
        long tempBytes = 0L;
        boolean exists = false;
        try {
            Path temp = pathGuard.resolve(session.getRootId(), session.getRelPath())
                    .getParent().resolve(session.getTempName());
            exists = Files.exists(temp);
            if (exists) {
                tempBytes = Files.size(temp);
            }
        } catch (RuntimeException | IOException e) {
            // 根目录被删、临时文件被手动清掉都算正常情况，列表照常展示
            log.debug("读取临时文件状态失败 {}: {}", session.getTempName(), e.getMessage());
        }
        return UploadSessionView.of(session, exists, tempBytes, now);
    }

    /**
     * 启动时清掉老版本留下的非上传中会话行。
     *
     * <p>老版本把「已完成 / 已取消 / 已过期」也留在表里，而这一版的前提是「表里每一行都在传」。
     * 不清掉的话，按路径续传会把一条 EXPIRED 当成活跃会话，客户端拿到它、写第一片才被拒，
     * 断点续传就莫名其妙失效了。这些行的临时文件与分片行在当年就已经删过，删行不会漏磁盘文件。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void purgeLegacyStatuses() {
        int removed = sessions.deleteByStatusNot(UploadSession.STATUS_UPLOADING);
        if (removed > 0) {
            log.info("启动清理历史会话状态行 {} 个（老版本的已完成 / 已取消 / 已过期）", removed);
        }
    }
}
