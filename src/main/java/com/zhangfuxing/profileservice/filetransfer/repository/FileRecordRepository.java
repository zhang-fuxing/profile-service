package com.zhangfuxing.profileservice.filetransfer.repository;

import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface FileRecordRepository extends JpaRepository<FileRecord, Long>,
        JpaSpecificationExecutor<FileRecord> {

    Optional<FileRecord> findByFileIdAndStatus(String fileId, Integer status);

    /** 批量逻辑删除用：一次取出还在用的那些记录，找不到的就是别人已经删过了 */
    List<FileRecord> findByFileIdInAndStatus(Collection<String> fileIds, Integer status);

    /** 管理端按 fileId 查记录（含回收站里的） */
    Optional<FileRecord> findByFileId(String fileId);

    /** 运维概览：按状态统计条数（0 在用 / 1 回收站） */
    long countByStatus(Integer status);

    Optional<FileRecord> findByRootIdAndPathHash(String rootId, String pathHash);

    List<FileRecord> findByRootIdAndRelPathStartingWithAndStatus(String rootId, String prefix, Integer status);

    /** 目录列表用：一次查出一批路径的记录，避免按文件逐个查库（N+1） */
    List<FileRecord> findByRootIdAndStatusAndRelPathIn(String rootId, Integer status, Collection<String> relPaths);

    /**
     * 目录列表用：一次查出在用与回收站两种状态的记录。
     *
     * <p>目录浏览要「看不见回收站里的文件」，但同一个 relPath 上可能既有在用记录、
     * 也有历史删除记录，分两次查既多一次往返、又可能拿到口径不一致的两批数据。</p>
     */
    List<FileRecord> findByRootIdAndStatusInAndRelPathIn(String rootId, Collection<Integer> status,
                                                         Collection<String> relPaths);

    /** 秒传用：按内容哈希找已有副本，优先返回较早的记录 */
    List<FileRecord> findBySha256AndStatusOrderByIdAsc(String sha256, Integer status);

    long countByRootIdAndStatus(String rootId, Integer status);

    /** 回收站：按删除时间先后取出超期记录，分批清理 */
    List<FileRecord> findTop200ByStatusAndDeleteTimeBeforeOrderByDeleteTimeAsc(Integer status, LocalDateTime time);

    /** 回收站列表 */
    List<FileRecord> findAllByStatusOrderByDeleteTimeDesc(Integer status);

    /**
     * 清空回收站时按 id 游标分批取。
     *
     * <p>不用「取前 N 条」循环：删除失败的记录会留在库里，下一轮又被取到，永远删不完。
     * 用 {@code id > cursor} 保证每轮只往前走，失败的那条直接跳过（记日志）。</p>
     */
    List<FileRecord> findTop500ByStatusAndIdGreaterThanOrderByIdAsc(Integer status, Long id);

    /** 配额账本：全部有效文件占用的总字节数（回收站里的不算，物理删除后自然消失） */
    @Query("select coalesce(sum(f.fileSize), 0) from FileRecord f where f.status = 0")
    long sumActiveSize();

    /** 配额账本：某个主体占用的总字节数 */
    @Query("select coalesce(sum(f.fileSize), 0) from FileRecord f where f.status = 0 and f.ownerSubject = :subject")
    long sumActiveSizeBySubject(@Param("subject") String subject);

    /** 批量补齐历史数据的归属信息时用 */
    List<FileRecord> findByOwnerSubjectIsNull();

    /** 管理端按 fileId 批量查记录（含回收站），清理失效记录前先确认这批 id 真实存在 */
    List<FileRecord> findByFileIdIn(Collection<String> fileIds);

    /**
     * 批量删除记录行。
     *
     * <p>写成一条 {@code delete ... where file_id in (...)} 而不是
     * {@code deleteAll(findAll(...))}：后者会先按 id 逐条 load 再逐条 delete，
     * 一千条就是两千次往返。这里只删库里的行，不碰磁盘——失效记录的磁盘文件本来就不存在。</p>
     *
     * @param fileIds 文件 id 集合，调用方保证非空且已去重
     * @return 实际删除的行数
     */
    @Modifying
    @Transactional
    @Query("delete from FileRecord f where f.fileId in :fileIds")
    int deleteByFileIdIn(@Param("fileIds") Collection<String> fileIds);
}
