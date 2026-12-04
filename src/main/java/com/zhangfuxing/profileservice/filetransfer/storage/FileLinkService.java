package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/**
 * 下载链接签名服务。
 *
 * <p>签名内容只有 {@code fileId:expiresAt}，用 HMAC-SHA256 计算后转 16 进制。
 * 这样链接不携带任何密钥，也无法通过修改 fileId 或过期时间伪造——改任何一个字节签名都不再匹配。
 * 不引第三方 JWT 库：多一个依赖，多一处密钥管理，收益为零。</p>
 */
@Slf4j
@Component
public class FileLinkService {

    private static final String ALGORITHM = "HmacSHA256";

    private final byte[] secret;
    private final long defaultExpireSeconds;
    private final long maxExpireSeconds;

    public FileLinkService(FileStorageProperties properties) {
        FileStorageProperties.Auth.Signature signature = properties.getAuth().getSignature();
        if (!StringUtils.hasText(signature.getSecret())) {
            throw new IllegalStateException("file.storage.auth.signature.secret 未配置，无法签发下载链接");
        }
        this.secret = signature.getSecret().getBytes(StandardCharsets.UTF_8);
        this.defaultExpireSeconds = signature.getDefaultExpireSeconds();
        this.maxExpireSeconds = signature.getMaxExpireSeconds();
        if (maxExpireSeconds <= 0 || defaultExpireSeconds <= 0 || defaultExpireSeconds > maxExpireSeconds) {
            throw new IllegalStateException("签名有效期配置不合法：default 必须为正且不超过 max");
        }
    }

    /**
     * 签发下载路径。
     *
     * @param fileId        文件业务标识
     * @param expireSeconds 有效期秒数，为空或非正数时取默认值
     * @param contextPath   应用部署前缀（{@code request.getContextPath()}），无前缀传空
     * @return 带 expires 与 signature 的站内路径
     */
    public String issue(String fileId, Long expireSeconds, String contextPath) {
        long seconds = (expireSeconds == null || expireSeconds <= 0) ? defaultExpireSeconds : expireSeconds;
        if (seconds > maxExpireSeconds) {
            throw new BizException(40010, "有效期超过上限 " + maxExpireSeconds + " 秒");
        }
        long expiresAt = Instant.now().getEpochSecond() + seconds;
        // 链接里必须带部署前缀：应用挂在 context-path 下时，少了它这个 URL 直接 404
        String prefix = StringUtils.hasText(contextPath) ? contextPath : "";
        return prefix + "/api/v1/files/" + fileId + "/download?expires=" + expiresAt
                + "&signature=" + sign(fileId, expiresAt);
    }

    /** 过期时间点（epoch 秒），供调用方展示 */
    public long expiresAt(Long expireSeconds) {
        long seconds = (expireSeconds == null || expireSeconds <= 0) ? defaultExpireSeconds : expireSeconds;
        return Instant.now().getEpochSecond() + seconds;
    }

    /**
     * 校验签名。
     *
     * @param fileId    路径中的文件标识
     * @param expiresAt 过期时间戳（秒）
     * @param signature 16 进制签名
     * @return 未过期且签名匹配返回 true
     */
    public boolean verify(String fileId, Long expiresAt, String signature) {
        if (!StringUtils.hasText(fileId) || expiresAt == null || !StringUtils.hasText(signature)) {
            return false;
        }
        long now = Instant.now().getEpochSecond();
        if (expiresAt < now) {
            return false;
        }
        // 防止有人拿着旧密钥签出的超长链接长期有效
        if (expiresAt - now > maxExpireSeconds) {
            return false;
        }
        byte[] expected = sign(fileId, expiresAt).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = signature.toLowerCase().getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    private String sign(String fileId, long expiresAt) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            byte[] raw = mac.doFinal((fileId + ":" + expiresAt).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(raw);
        } catch (Exception e) {
            // 算法固定存在、密钥非空，走到这里说明 JDK 环境异常，直接失败比放行安全
            throw new IllegalStateException("计算下载签名失败", e);
        }
    }
}
