package com.zhangfuxing.profileservice.filetransfer.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 数据库里的 API Key。
 *
 * <p>和配置文件里的密钥并存：配置文件是「部署时就存在、随进程启动」的那几把，
 * 这张表是「运行期签发、可随时停用」的那些。两者最终都归一到同一个主体名，
 * 于是审计、配额、限速、会话票据都不用区分来源。</p>
 *
 * <p><b>不存明文</b>：只留 SHA-256 与给人看的前缀。明文只在创建响应里出现一次，
 * 丢了只能轮换——这是有意为之，能读出来的密钥迟早会被读出来。</p>
 *
 * <p>唯一约束<br>
 * {@code key_hash} 保证等值查询走唯一索引；{@code name} 保证主体名全局唯一，
 * 否则两把 Key 共用一个名字会把配额和审计混在一起。</p>
 */
@Getter
@Setter
@Entity
@Table(name = "t_api_key", indexes = {
        @Index(name = "uk_api_key_id", columnList = "key_id", unique = true),
        @Index(name = "uk_api_key_hash", columnList = "key_hash", unique = true),
        @Index(name = "uk_api_key_name", columnList = "name", unique = true),
        @Index(name = "idx_api_key_status", columnList = "status,expires_at")
})
public class ApiKeyRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 对外标识，停用与轮换只认它，避免把哈希暴露到 URL 里 */
    @Column(name = "key_id", length = 64, nullable = false)
    private String keyId;

    /** 主体名：进审计、进配额账本、写进会话票据 */
    @Column(name = "name", length = 64, nullable = false)
    private String name;

    /** SHA-256(明文) 的十六进制，定长 64 */
    @Column(name = "key_hash", length = 64, nullable = false)
    private String keyHash;

    /** 明文前缀（ft_ + 8 位），只用于界面上认出「是哪一把」 */
    @Column(name = "key_prefix", length = 16, nullable = false)
    private String keyPrefix;

    /** 是否允许访问 /api/v1/admin/**；1 是 */
    @Column(name = "admin", nullable = false)
    private Integer admin = 0;

    /**
     * 会话档位：SHORT / LONG，决定这把 Key 换出的票据「闲置多久失效」。
     *
     * <p>老数据没有这一列，读出来是 null，代码里一律按 SHORT 处理——
     * 短会话是安全方向上的默认值，历史 Key 不该因为升级突然变成长会话。</p>
     */
    @Column(name = "session_type", length = 16)
    private String sessionType = "SHORT";

    /** 0 正常 / 1 已停用（可恢复）/ 2 已删除（不可恢复，仅留痕） */
    @Column(name = "status", nullable = false)
    private Integer status = 0;

    /** 到期时间；null 表示长期有效（由配置允许） */
    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    /** 签发人主体名 */
    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    @Column(name = "revoke_time")
    private LocalDateTime revokeTime;

    /** 彻底删除的时间；此时 key_hash 已被擦除，旧明文永远不可能再匹配 */
    @Column(name = "delete_time")
    private LocalDateTime deleteTime;

    /** 最近一次被使用的时间，按分钟节流更新，避免每个分片都写一行 */
    @Column(name = "last_used_time")
    private LocalDateTime lastUsedTime;

    @Column(name = "remark", length = 255)
    private String remark;
}
