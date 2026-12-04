package com.zhangfuxing.profileservice.filetransfer.repository;

import com.zhangfuxing.profileservice.filetransfer.entity.UploadSession;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface UploadSessionRepository
        extends JpaRepository<UploadSession, Long>, JpaSpecificationExecutor<UploadSession> {

    Optional<UploadSession> findByUploadId(String uploadId);

    /** 断点续传用：同一目录路径下仍在进行中的会话 */
    Optional<UploadSession> findFirstByRootIdAndPathHashAndStatusOrderByIdDesc(
            String rootId, String pathHash, Integer status);

    List<UploadSession> findByStatusAndUpdateTimeBefore(Integer status, LocalDateTime time);

    /** 控制台批量清理的候选：最久没动静的排前面，单次最多取一批，避免一次事务里删太多行 */
    List<UploadSession> findTop2000ByStatusAndUpdateTimeBeforeOrderByUpdateTimeAsc(
            Integer status, LocalDateTime time);

    long countByStatus(Integer status);

    /**
     * 控制台汇总用：取「上传中」会话，按更新时间正序。
     *
     * <p>汇总需要按临时文件的实际大小累加，SQL 里算不出来（文件大小只在磁盘上），
     * 所以只能把会话捞出来逐条 stat。上限 2000 条，正常部署远到不了。</p>
     */
    List<UploadSession> findTop2000ByStatusOrderByUpdateTimeAsc(Integer status);

    /** 控制台汇总：空闲会话占用的预留空间 */
    @Query("select coalesce(sum(s.totalSize), 0) from UploadSession s "
            + "where s.status = :status and s.updateTime < :before")
    long sumTotalSizeByStatusAndUpdateTimeBefore(@Param("status") Integer status,
                                                 @Param("before") LocalDateTime before);

    long countByStatusAndUpdateTimeBefore(Integer status, LocalDateTime before);

    /**
     * 控制台取消：把「上传中」的会话整行删掉，抢到了才允许删临时文件。
     *
     * <p>返回行数是唯一的仲裁：删除是带条件的单条 SQL，删到 1 行说明这一刻会话还活着、
     * 归我处理；删到 0 行说明它刚好被 complete 或清理任务收走了。分片写入每次都
     * {@code findByUploadId} 重新取会话，行没了就写不进去，所以删行之后不会再有人往
     * 这个临时文件里追加。</p>
     *
     * @return 1 表示抢占成功，可以安全删临时文件；0 表示会话已经不在了，什么都没动
     */
    @Modifying(clearAutomatically = true)
    @Query("delete from UploadSession s where s.uploadId = :uploadId and s.status = :status")
    int deleteByUploadIdAndStatus(@Param("uploadId") String uploadId,
                                  @Param("status") Integer status);

    /**
     * 条件式回收：只有「此刻仍然空闲」才会删掉。
     *
     * <p>这样清理任务和正在写入的分片之间不需要加锁——分片写入会刷新 update_time，
     * 只要客户端真的在传，这里就删不到任何行。反过来，删到了说明真的没人动它。</p>
     *
     * @return 1 表示抢到并删掉了，可以安全删文件；0 表示期间有人写过，跳过
     */
    @Modifying(clearAutomatically = true)
    @Query("delete from UploadSession s where s.id = :id and s.status = :status "
            + "and s.updateTime < :deadline")
    int deleteByIdAndStatusAndUpdateTimeBefore(@Param("id") Long id,
                                               @Param("status") Integer status,
                                               @Param("deadline") LocalDateTime deadline);

    /**
     * 清掉历史遗留的非上传中会话行。
     *
     * <p>老版本把「已完成 / 已取消 / 已过期」也留在表里。它们没有读取方，但会干扰
     * 这一版「一行必然在进行中」的假设（比如按路径续传时把一条 EXPIRED 当成活跃会话），
     * 所以启动时和每天清理时顺手删干净。这些行的临时文件与分片行在当年就已经删过了。</p>
     *
     * @param status 唯一合法状态，其它值全部删除
     * @return 删除行数
     */
    @Modifying(clearAutomatically = true)
    @Query("delete from UploadSession s where s.status <> :status or s.status is null")
    int deleteByStatusNot(@Param("status") Integer status);

    /** 孤儿扫描用：所有进行中会话的临时文件名 */
    @Query("select s.tempName from UploadSession s where s.status = :status")
    List<String> findTempNamesByStatus(@Param("status") Integer status);

    /**
     * 配额账本：在途预留。
     *
     * <p>未完成会话的 total_size 是已经预分配出去的磁盘（init 时 setLength），
     * 它还没变成正式文件，但确实占了空间，所以必须算进「已用」，否则并发 init 能把磁盘超额订出去。</p>
     */
    @Query("select coalesce(sum(s.totalSize), 0) from UploadSession s where s.status = :status")
    long sumTotalSizeByStatus(@Param("status") Integer status);

    @Query("select coalesce(sum(s.totalSize), 0) from UploadSession s where s.status = :status "
            + "and s.ownerSubject = :subject")
    long sumTotalSizeByStatusAndSubject(@Param("status") Integer status, @Param("subject") String subject);
}
