package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.dto.BatchDeleteResult;
import com.zhangfuxing.profileservice.filetransfer.dto.PurgeAllResult;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 删除与回收站。
 *
 * <p>删除分三层，语义必须分清：</p>
 * <ol>
 *   <li><b>逻辑删除</b>：只把 status 置 1、记 deleteTime，文件原地不动，可恢复；</li>
 *   <li><b>物理清除</b>：立即删磁盘文件并删记录，不可恢复；</li>
 *   <li><b>超期清理</b>：定时把超过保留期的逻辑删除记录物理清除。</li>
 * </ol>
 *
 * <p>为什么不把文件挪到专用回收站目录：跨目录挪动大文件等于复制 + 删除，
 * 几百 GB 的文件会白占一倍磁盘、还要担心中途失败。原地软删只改一行记录。</p>
 */
@Slf4j
@Service
public class RecycleService {

    /** 单次批量删除的条数上限：给一次误操作封个顶，正常场景几百个文件足够 */
    private static final int BATCH_DELETE_LIMIT = 1000;

    private final FileRecordRepository repository;
    private final PathGuard pathGuard;
    private final FileStorageProperties properties;

    public RecycleService(FileRecordRepository repository, PathGuard pathGuard,
                          FileStorageProperties properties) {
        this.repository = repository;
        this.pathGuard = pathGuard;
        this.properties = properties;
    }

    /**
     * 逻辑删除：进回收站，文件保留。
     */
    @Transactional
    public FileRecord moveToRecycle(String fileId) {
        FileRecord record = repository.findByFileIdAndStatus(fileId, 0)
                .orElseThrow(() -> new BizException(40400, "文件不存在: " + fileId));
        record.setStatus(1);
        record.setDeleteTime(LocalDateTime.now());
        log.info("文件进入回收站 fileId={} path={}/{}", fileId, record.getRootId(), record.getRelPath());
        return repository.save(record);
    }

    /**
     * 批量逻辑删除：一次把多个文件送进回收站，文件本身不动，全部可恢复。
     *
     * <p>找不到的 id 不报错、计入 {@code notFound}：列表是用户几秒前看到的，
     * 别人（或者定时清理）先删掉一两个很正常，为这个整批失败没有意义。
     * 这也让「全选 → 删除」在两边并发时不会互相踢。</p>
     *
     * <p>整个批量放在一个事务里：只改记录、不碰磁盘，几百条也是毫秒级；
     * 要么整批进回收站，要么一条都不进，不会留半截状态。</p>
     */
    @Transactional
    public BatchDeleteResult moveToRecycleBatch(List<String> fileIds) {
        List<String> ids = fileIds == null ? List.of()
                : fileIds.stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
        if (ids.isEmpty()) {
            throw new BizException(40005, "要删除的文件列表为空");
        }
        if (ids.size() > BATCH_DELETE_LIMIT) {
            throw new BizException(40026, "单次最多删除 " + BATCH_DELETE_LIMIT + " 个文件，请分批操作");
        }
        Map<String, FileRecord> found = new LinkedHashMap<>();
        for (FileRecord record : repository.findByFileIdInAndStatus(ids, 0)) {
            found.put(record.getFileId(), record);
        }
        LocalDateTime now = LocalDateTime.now();
        for (FileRecord record : found.values()) {
            record.setStatus(1);
            record.setDeleteTime(now);
        }
        repository.saveAll(found.values());
        int notFound = ids.size() - found.size();
        log.info("批量进入回收站：{} 条，未找到 {} 条", found.size(), notFound);
        return new BatchDeleteResult(found.size(), notFound, ids.size());
    }

    /**
     * 从回收站恢复。磁盘文件已丢失时直接拒绝，避免恢复出一条指向空气的记录。
     */
    @Transactional
    public FileRecord restore(String fileId) {
        FileRecord record = repository.findByFileIdAndStatus(fileId, 1)
                .orElseThrow(() -> new BizException(40402, "回收站中不存在该文件: " + fileId));
        Path path = pathGuard.resolve(record.getRootId(), record.getRelPath());
        if (!Files.isRegularFile(path)) {
            throw new BizException(40401, "磁盘文件已丢失，无法恢复: " + record.getRelPath());
        }
        record.setStatus(0);
        record.setDeleteTime(null);
        log.info("文件已从回收站恢复 fileId={} path={}/{}", fileId, record.getRootId(), record.getRelPath());
        return repository.save(record);
    }

    /**
     * 立即物理清除，不可恢复。
     *
     * <p><b>这是在用文件唯一的「直接删除」通道。</b> 与其他实现不同，这里不要求先进回收站：
     * {@link #findAny} 同时认 {@code status=0}（在用）与 {@code status=1}（已进回收站），
     * 所以 {@code DELETE /api/v1/files/{fileId}/purge} 对两种状态都成立——
     * 想跳过回收站时直接用这个接口，不必先逻辑删一次。</p>
     *
     * <p>返回原状态供审计区分「从回收站清除」和「直接从在用删除」。两者的破坏力一样，
     * 但事后追责时要能看出操作者当时有没有走回收站这一步。</p>
     *
     * @param fileId 文件 id
     * @return 被删除文件的定位信息与它删除前的状态
     */
    @Transactional
    public PurgeOutcome purge(String fileId) {
        FileRecord record = findAny(fileId);
        PurgeOutcome outcome = new PurgeOutcome(record.getFileId(), record.getRootId(), record.getRelPath(),
                record.getStatus() != null && record.getStatus() == 1);
        deletePhysical(record, true);
        return outcome;
    }

    /**
     * 一次物理删除的结果，只用于审计留痕和调用方回显，不对外暴露落盘路径。
     *
     * @param fileId      文件 id
     * @param rootId      安全目录
     * @param relPath     相对路径
     * @param fromRecycle 删除前是否已在回收站
     */
    public record PurgeOutcome(String fileId, String rootId, String relPath, boolean fromRecycle) {
    }

    /**
     * 每天凌晨 2:00 清理超过保留期的回收站记录。
     */
    @Scheduled(cron = "0 0 2 * * ?")
    public void purgeExpired() {
        int days = properties.getRecycle().getRetentionDays();
        if (days <= 0) {
            return;
        }
        LocalDateTime before = LocalDateTime.now().minusDays(days);
        int total = 0;
        while (true) {
            List<FileRecord> batch = repository
                    .findTop200ByStatusAndDeleteTimeBeforeOrderByDeleteTimeAsc(1, before);
            if (batch.isEmpty()) {
                break;
            }
            for (FileRecord record : batch) {
                try {
                    deletePhysical(record, false);
                } catch (Exception e) {
                    log.warn("清理回收站文件失败 fileId={} : {}", record.getFileId(), e.getMessage());
                }
            }
            total += batch.size();
            if (batch.size() < 200) {
                break;
            }
        }
        if (total > 0) {
            log.info("回收站超期清理完成，共处理 {} 条（保留 {} 天）", total, days);
        }
    }

    /**
     * 清空回收站：把当前所有逻辑删除的记录物理清除。
     *
     * <p>不加 {@code @Transactional}：这是批量删磁盘，事务开到底会把几百个文件的删除
     * 攥在同一个事务里，中途失败就全回滚，等于白删。每条独立提交，删一条算一条。</p>
     *
     * <p>按 id 游标分批，不用「取前 200 条再删」：删不掉的记录（文件被占用）会留在库里，
     * 用「取前 N 条」的写法下一轮又取到它，永远退不出去。游标只往前走，失败的直接跳过并记日志。</p>
     *
     * <p>只清回收站（{@code status=1}），在用的文件一条都不碰——这是它和「删目录」的区别。</p>
     */
    public PurgeAllResult purgeAll() {
        int deleted = 0;
        int failed = 0;
        long cursor = 0L;
        while (true) {
            List<FileRecord> batch = repository
                    .findTop500ByStatusAndIdGreaterThanOrderByIdAsc(1, cursor);
            if (batch.isEmpty()) {
                break;
            }
            for (FileRecord record : batch) {
                cursor = record.getId();
                try {
                    // strict=true：删磁盘失败要能区分出来，而不是悄悄把记录也删掉
                    deletePhysical(record, true);
                    deleted++;
                } catch (Exception e) {
                    failed++;
                    log.warn("清空回收站时删除失败 fileId={} path={}/{} : {}",
                            record.getFileId(), record.getRootId(), record.getRelPath(), e.getMessage());
                }
            }
            if (batch.size() < 500) {
                break;
            }
        }
        log.info("清空回收站完成：清除 {} 条，失败 {} 条", deleted, failed);
        return new PurgeAllResult(deleted, failed, deleted + failed);
    }

    /** 回收站列表，按删除时间倒序 */
    public List<FileRecord> listRecycleBin() {
        return repository.findAllByStatusOrderByDeleteTimeDesc(1);
    }

    private FileRecord findAny(String fileId) {
        return repository.findByFileIdAndStatus(fileId, 0)
                .or(() -> repository.findByFileIdAndStatus(fileId, 1))
                .orElseThrow(() -> new BizException(40400, "文件不存在: " + fileId));
    }

    /**
     * 删磁盘文件再删记录。顺序不能反：先删记录后删文件，一旦文件删失败就成了孤儿文件，永远查不到。
     *
     * @param strict 为 true 时删除失败抛业务异常（显式调用场景），为 false 时只记日志（定时清理场景）
     */
    private void deletePhysical(FileRecord record, boolean strict) {
        Path path = null;
        try {
            path = pathGuard.resolve(record.getRootId(), record.getRelPath());
        } catch (Exception e) {
            log.warn("解析物理路径失败，直接移除记录 fileId={} : {}", record.getFileId(), e.getMessage());
        }
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                if (strict) {
                    throw new BizException(50010, "物理文件删除失败: " + e.getMessage());
                }
                // 文件被占用等情况：保留记录，下一轮再试
                throw new IllegalStateException("物理文件删除失败", e);
            }
        }
        repository.delete(record);
        log.info("文件已物理清除 fileId={} path={}/{}", record.getFileId(), record.getRootId(), record.getRelPath());
    }
}
