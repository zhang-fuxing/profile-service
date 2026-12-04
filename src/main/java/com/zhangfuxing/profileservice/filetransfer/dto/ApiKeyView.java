package com.zhangfuxing.profileservice.filetransfer.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * API Key 的列表视图。永不包含明文——明文只在创建/轮换的响应里出现一次。
 *
 * <p>{@code source} 区分「配置文件里的」和「库里签发的」：前者在界面上只读，
 * 归运维通过重启或改配置管理，不接受运行期停用。</p>
 */
@Getter
@Setter
public class ApiKeyView {

    private String keyId;

    private String name;

    /** 明文前缀，如 ft_3f9a2c1b，用来认出是哪一把 */
    private String keyPrefix;

    /** 是否管理员 Key */
    private boolean admin;

    /** 会话档位：SHORT / LONG。只影响浏览器票据的闲置失效时长 */
    private String sessionType;

    /** 该档位对应的闲置失效分钟数，界面直接显示，不用自己换算 */
    private int sessionTtlMinutes;

    /** 0 正常 / 1 已停用（可恢复）/ 2 已彻底删除（不可恢复） */
    private int status;

    /** 是否已彻底删除；此时 key_hash 已擦除，任何明文都匹配不上这一行 */
    private boolean deleted;

    /** 是否已过期（status 仍为 0，但 expiresAt 已过） */
    private boolean expired;

    /** CONFIG：来自 file.storage.auth.keys；DB：来自 t_api_key */
    private String source;

    /** 能否在这里停用/删除（配置来源的不行） */
    private boolean revocable;

    /** 到期时间，null 表示长期 */
    private String expiresAt;

    private String createdBy;

    private String createTime;

    private String lastUsedTime;

    /** 彻底删除的时间，仅 status=2 时有值 */
    private String deleteTime;

    private String remark;
}
