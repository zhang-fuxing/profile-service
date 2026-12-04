package com.zhangfuxing.profileservice.filetransfer.repository;

import com.zhangfuxing.profileservice.filetransfer.entity.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

/**
 * 审计日志仓库。
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {

    /**
     * 按保留期清理过期日志。
     *
     * @param before 早于该时间的记录会被删除
     * @return 删除行数
     */
    @Modifying
    @Query("delete from AuditLog a where a.createTime < :before")
    int deleteBefore(@Param("before") LocalDateTime before);
}
