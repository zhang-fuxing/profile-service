package com.zhangfuxing.profileservice.filetransfer.config;

import com.zhangfuxing.profileservice.filetransfer.enums.SessionType;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 会话档位到具体时长的唯一换算点。
 *
 * <p>为什么要单独抽出来：签发票据（{@link com.zhangfuxing.profileservice.filetransfer.web.SessionTicketService}）
 * 和界面展示（密钥列表要显示「8 小时」）必须给出同一个数。如果各算一套，
 * 一旦配置里的长会话被降级（配得比短会话还短），界面会显示一个实际不生效的时长。</p>
 *
 * <p>两档都是<b>闲置超时才失效</b>，不是会话总时长——票据按活跃度滑动续期。</p>
 */
@Slf4j
@Component
public class SessionPolicy {

    /** 长会话的告警阈值：超过 24 小时就等于常驻登录了 */
    private static final int LONG_TTL_WARN_MINUTES = 24 * 60;

    private final int shortMinutes;

    private final int longMinutes;

    /** 长会话是否真的比短会话长；false 表示 LONG 档实际按短会话处理 */
    private final boolean longEnabled;

    public SessionPolicy(FileStorageProperties properties) {
        FileStorageProperties.Auth.Session session = properties.getAuth().getSession();
        this.shortMinutes = Math.max(1, session.getTtlMinutes());
        int configured = session.getLongTtlMinutes();
        if (configured > shortMinutes) {
            this.longMinutes = configured;
            this.longEnabled = true;
        } else {
            this.longMinutes = this.shortMinutes;
            this.longEnabled = false;
        }
    }

    @PostConstruct
    void report() {
        if (!longEnabled) {
            log.info("长会话未启用（long-ttl-minutes 不大于 ttl-minutes），LONG 档按短会话 {} 分钟处理", shortMinutes);
            return;
        }
        log.info("会话时长：短会话 {} 分钟，长会话 {} 分钟", shortMinutes, longMinutes);
        if (longMinutes > LONG_TTL_WARN_MINUTES) {
            log.warn("长会话 {} 分钟超过 24 小时：票据会跨天有效，确认这是你要的", longMinutes);
        }
    }

    /**
     * 某档位的有效期（分钟）。
     *
     * @param sessionType 档位，null 按短会话
     * @return 分钟数
     */
    public int ttlMinutesOf(SessionType sessionType) {
        return sessionType == SessionType.LONG ? longMinutes : shortMinutes;
    }

    /**
     * 某档位的有效期（秒）。票据签发与 Cookie Max-Age 都用它。
     *
     * @param sessionType 档位，null 按短会话
     * @return 秒数
     */
    public long ttlSecondsOf(SessionType sessionType) {
        return ttlMinutesOf(sessionType) * 60L;
    }

    /** 短会话分钟数 */
    public int shortMinutes() {
        return shortMinutes;
    }

    /** 长会话分钟数；未启用时等于短会话 */
    public int longMinutes() {
        return longMinutes;
    }

    /** 长会话是否可用（配置上大于短会话） */
    public boolean longEnabled() {
        return longEnabled;
    }
}
