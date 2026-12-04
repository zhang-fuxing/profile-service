package com.zhangfuxing.profileservice.filetransfer.enums;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;

/**
 * 会话档位：同一把 API Key 换出的浏览器票据，可以用两种寿命。
 *
 * <p>为什么要分档：短票据的价值是「泄漏后很快作废」，适合日常页面操作；
 * 但值守场景下（开个会、吃个饭回来接着干）30 分钟就得重新输 Key，很难受。
 * 与其把所有人都放宽，不如让每把 Key 自己声明——给运维的 Key 标长会话，
 * 给外部合作方的 Key 保持短会话。</p>
 *
 * <p>档位只表达「哪一档」，具体多少分钟由
 * {@code file.storage.auth.session.ttl-minutes} 与 {@code long-ttl-minutes} 决定。
 * 不在 Key 上直接存分钟数，是为了让安全边界留在部署配置里：
 * 签发接口只能选档，签不出「有效期一年」的票据。</p>
 *
 * <p>两档都是<b>闲置超时才失效</b>（票据滑动续期），不是会话总时长上限。</p>
 */
public enum SessionType {

    /** 短会话，默认档 */
    SHORT,

    /** 长会话，需要部署方显式配置 long-ttl-minutes 并且显式签发 */
    LONG;

    /**
     * 严格解析，供接口入参校验：非法值直接报 40035。
     *
     * @param value 前端/调用方传来的字符串，null 与空串按短会话处理
     * @return 档位
     */
    public static SessionType parse(String value) {
        if (value == null || value.isBlank()) {
            return SHORT;
        }
        String trimmed = value.trim();
        if ("SHORT".equalsIgnoreCase(trimmed)) {
            return SHORT;
        }
        if ("LONG".equalsIgnoreCase(trimmed)) {
            return LONG;
        }
        throw new BizException(40035, "会话档位只能是 SHORT 或 LONG，收到: " + value);
    }

    /**
     * 宽松解析，供读库与读票据：脏数据不能让认证整条挂掉，一律退回短会话。
     *
     * @param value 库里的列值或配置值
     * @return 档位，无法识别时为 {@link #SHORT}
     */
    public static SessionType orShort(String value) {
        if (value == null || value.isBlank()) {
            return SHORT;
        }
        String trimmed = value.trim();
        if ("LONG".equalsIgnoreCase(trimmed)) {
            return LONG;
        }
        return SHORT;
    }
}
