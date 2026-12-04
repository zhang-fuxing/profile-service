package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.config.SessionPolicy;
import com.zhangfuxing.profileservice.filetransfer.enums.SessionType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * 浏览器会话票据。
 *
 * <p>解决的问题不是"加密传输"（那是 TLS 的事），而是两件真问题：</p>
 * <ol>
 *   <li><b>寿命</b>：API Key 是长期凭证，一旦泄漏永久有效；票据闲置即失效。</li>
 *   <li><b>可读性</b>：票据放 HttpOnly Cookie，页面 JS 读不到，XSS 也偷不走。</li>
 * </ol>
 *
 * <p>寿命分两档：短会话（默认 30 分钟）与长会话（默认 8 小时），由每把 Key 的
 * {@code session-type} 决定，具体分钟数在 {@code file.storage.auth.session} 里配。
 * 两档都是<b>闲置超时才失效</b>——票据按活跃度滑动续期，一直有请求就不会中断。</p>
 *
 * <p>实现上不落库：{@code v1.<payload>.<hmac>} 自校验，重启后只要签名密钥不变仍然有效。
 * 代价是没法逐张吊销——所以校验时要求票据里的主体在当前配置里仍然存在，
 * 删掉密钥即等于吊销它签出的所有票据。</p>
 *
 * @author kingshine
 */
@Slf4j
@Service
public class SessionTicketService {

    private static final String VERSION = "v1";

    /** 票据自校验用的签名密钥派生标签，跟下载签名密钥分开用 */
    private static final String DERIVE_LABEL = "session-ticket-v1";

    private final byte[] secret;
    private final SessionPolicy sessionPolicy;
    private final String cookieName;
    private final boolean cookieSecure;

    public SessionTicketService(FileStorageProperties properties, SessionPolicy sessionPolicy) {
        FileStorageProperties.Auth auth = properties.getAuth();
        FileStorageProperties.Auth.Session session = auth.getSession();
        this.sessionPolicy = sessionPolicy;
        this.cookieName = session.getCookieName();
        this.cookieSecure = session.isCookieSecure();
        this.secret = resolveSecret(session.getSecret(), auth.getSignature().getSecret());
        log.info("会话票据已启用：cookie={}, 短会话={} 分钟, 长会话={} 分钟, secure={}",
                cookieName, sessionPolicy.shortMinutes(), sessionPolicy.longMinutes(), cookieSecure);
    }

    /** 票据内容：主体名、是否 admin、过期时间（epoch 秒）、签发时的有效期（秒） */
    public record Ticket(String principal, boolean admin, long expiresAt, long ttlSeconds) {

        public long ttlSecondsLeft() {
            return Math.max(0, expiresAt - Instant.now().getEpochSecond());
        }
    }

    /**
     * 签发一张票据。
     *
     * @param principal   主体名（即 API Key 的 name）
     * @param admin       是否管理员
     * @param sessionType 会话档位，null 按短会话
     * @return 票据对象，{@link #encode(Ticket)} 后写入 Cookie
     */
    public Ticket issue(String principal, boolean admin, SessionType sessionType) {
        long ttl = ttlSecondsOf(sessionType);
        return new Ticket(principal, admin, Instant.now().getEpochSecond() + ttl, ttl);
    }

    public String encode(Ticket ticket) {
        String payload = String.join("\n", ticket.principal(), ticket.admin() ? "1" : "0",
                String.valueOf(ticket.expiresAt()), String.valueOf(ticket.ttlSeconds()));
        String body = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        String signed = VERSION + "." + body;
        return signed + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(signed));
    }

    /**
     * 验签并解析票据。任何一段不对都返回 empty，不给调用方区分「格式错 / 签名错 / 过期」。
     *
     * <p>兼容升级前的 3 段票据（没有 ttl 字段）：按短会话处理，下一次续期会换成 4 段。</p>
     *
     * @param token Cookie 里的原始值
     * @return 合法票据
     */
    public Optional<Ticket> decode(String token) {
        if (!StringUtils.hasText(token)) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !VERSION.equals(parts[0])) {
            return Optional.empty();
        }
        String signed = parts[0] + "." + parts[1];
        byte[] expected = hmac(signed);
        byte[] actual;
        try {
            actual = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        // 常量时间比较，避免按字节试探签名
        if (!MessageDigest.isEqual(expected, actual)) {
            return Optional.empty();
        }
        try {
            String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            String[] fields = payload.split("\n");
            if (fields.length != 3 && fields.length != 4) {
                return Optional.empty();
            }
            long expiresAt = Long.parseLong(fields[2]);
            if (expiresAt <= Instant.now().getEpochSecond()) {
                return Optional.empty();
            }
            long ttl = fields.length == 4 ? Long.parseLong(fields[3]) : sessionPolicy.ttlSecondsOf(SessionType.SHORT);
            return Optional.of(new Ticket(fields[0], "1".equals(fields[1]), expiresAt, ttl));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    public String cookieName() {
        return cookieName;
    }

    public boolean cookieSecure() {
        return cookieSecure;
    }

    /**
     * 某档位对应的有效期（秒）。
     *
     * @param sessionType 档位，null 按短会话
     * @return 秒数
     */
    public long ttlSecondsOf(SessionType sessionType) {
        return sessionPolicy.ttlSecondsOf(sessionType);
    }

    /**
     * 构造票据 Cookie。过滤器的滑动续期与 AuthController 的换票/退出共用同一份属性，
     * 避免两处写出不一样的 HttpOnly/SameSite。
     *
     * @param value      票据原文，空字符串表示清除
     * @param secure     是否加 Secure（请求是 https 或配置强制）
     * @param ttlSeconds Cookie 的 Max-Age，取该票据自身有效期；清除时传 0
     * @param path       Cookie 作用路径。应用挂在 {@code context-path} 下时收窄到该子路径，
     *                   免得同域其它应用也收到这张票据
     */
    public org.springframework.http.ResponseCookie buildCookie(String value, boolean secure, long ttlSeconds,
                                                               String path) {
        Duration maxAge = ttlSeconds > 0 ? Duration.ofSeconds(ttlSeconds) : Duration.ZERO;
        return org.springframework.http.ResponseCookie.from(cookieName, value)
                .httpOnly(true)
                .sameSite("Strict")
                .path(path == null || path.isEmpty() ? "/" : path)
                .maxAge(maxAge)
                .secure(secure)
                .build();
    }

    /**
     * 是否该给这张票据续期。
     *
     * <p>策略是「剩余不足本票据有效期的一半就换新的」。用票据自带的 ttl 而不是当前配置，
     * 是因为签发之后配置可能被改过——按签发时的语义走，行为可预测。
     * 长上传（几百 GB）每个分片都带 Cookie，只要还有请求在流动票据就一直有效。</p>
     *
     * @param ticket 当前票据
     * @return true 表示需要下发新票
     */
    public boolean shouldRenew(Ticket ticket) {
        long left = ticket.expiresAt() - Instant.now().getEpochSecond();
        return left < ticket.ttlSeconds() / 2;
    }

    private byte[] hmac(String content) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(content.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("会话票据签名失败", e);
        }
    }

    /**
     * 签名密钥：优先用独立配置；没配就由下载签名密钥派生，避免多一个必填项。
     * 两个都没配时随机生成，效果是重启后旧票据全部失效（安全方向上的退化是可接受的）。
     */
    private byte[] resolveSecret(String sessionSecret, String signatureSecret) {
        if (StringUtils.hasText(sessionSecret)) {
            return sessionSecret.getBytes(StandardCharsets.UTF_8);
        }
        if (StringUtils.hasText(signatureSecret)) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(signatureSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                return mac.doFinal(DERIVE_LABEL.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        log.warn("未配置会话票据密钥，本次启动使用随机密钥，重启后所有票据失效");
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        return random;
    }
}
