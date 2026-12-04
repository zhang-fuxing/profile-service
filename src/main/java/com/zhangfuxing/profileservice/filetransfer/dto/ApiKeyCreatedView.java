package com.zhangfuxing.profileservice.filetransfer.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 创建 / 轮换密钥的响应。
 *
 * <p>这是明文 Key 唯一一次离开服务端的地方。前端应当把它展示一次、提供复制，
 * 关掉弹层后不再提供二次查看——服务端也确实拿不出来。</p>
 */
@Getter
@Setter
public class ApiKeyCreatedView {

    private String keyId;

    private String name;

    /** 明文密钥，形如 ft_xxxxxxxx<随机串>；只在此响应里出现 */
    private String key;

    private String keyPrefix;

    private boolean admin;

    /** 会话档位：SHORT / LONG */
    private String sessionType;

    /** 该档位对应的闲置失效分钟数 */
    private int sessionTtlMinutes;

    /** 到期时间，null 表示长期有效 */
    private String expiresAt;

    /** 提示语，直接显示给操作人 */
    private String notice;
}
