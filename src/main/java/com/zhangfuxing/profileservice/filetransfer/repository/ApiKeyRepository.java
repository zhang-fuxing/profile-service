package com.zhangfuxing.profileservice.filetransfer.repository;

import com.zhangfuxing.profileservice.filetransfer.entity.ApiKeyRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 数据库 API Key 的读写。
 *
 * <p>全部按唯一索引等值查询：认证路径上是 {@code keyHash}，管理路径上是 {@code keyId}，
 * 票据主体校验是 {@code name}。没有模糊查询，也就没有全表扫。</p>
 */
public interface ApiKeyRepository extends JpaRepository<ApiKeyRecord, Long>,
        JpaSpecificationExecutor<ApiKeyRecord> {

    /** 认证：按明文哈希找，命中后还要自己判状态与有效期 */
    Optional<ApiKeyRecord> findByKeyHash(String keyHash);

    Optional<ApiKeyRecord> findByKeyId(String keyId);

    /** 票据主体校验：name 唯一 */
    Optional<ApiKeyRecord> findByName(String name);

    boolean existsByName(String name);

    long countByStatus(Integer status);

    /**
     * 只更新「最后使用时间」这一个字段。
     *
     * <p>不能整实体 save：认证在过滤器里跑，实体是刚读出来的快照，
     * 若同一时刻管理端刚把它停用，整行回写会把 status 覆盖回 0，停用就白做了。
     * 定向 UPDATE 顺带带上 {@code status = 0}，停用后自然不再更新。</p>
     *
     * @param id   主键
     * @param time 时间
     * @return 影响行数，0 表示已被停用
     */
    @Modifying
    @Transactional
    @Query("update ApiKeyRecord k set k.lastUsedTime = :time where k.id = :id and k.status = 0")
    int touch(@Param("id") Long id, @Param("time") LocalDateTime time);
}
