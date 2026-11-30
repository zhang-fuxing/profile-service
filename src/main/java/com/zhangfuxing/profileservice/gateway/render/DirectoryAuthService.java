package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.DirectoryAuthDefinition;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;

/**
 * 目录共享的登录认证：RSA 解密前端提交的密码 + HMAC 签名的会话 Cookie。
 *
 * <p>密码加密使用 RSA-OAEP-SHA256：浏览器用内置的 node-forge（纯 JS，不依赖安全上下文）
 * 以服务端下发的公钥（SPKI Base64）加密，服务端用 JDK 内置 JCA 解密。必须显式指定 OAEP 参数
 * （摘要与 MGF1 都用 SHA-256），否则 SunJCE 的默认 MGF1 是 SHA-1，与前端结果不兼容。</p>
 *
 * <p>会话不落存储：Cookie 值为 {@code v1.<username>.<expires>.<hmac>}，用进程内随机密钥签名，
 * 校验时比对签名与过期时间。进程重启后旧会话自然失效。</p>
 */
@Component
public class DirectoryAuthService {

    /** 前端必须声明的加密算法标识。 */
    public static final String PASSWORD_ALGORITHM = "rsa-oaep-sha256";

    /** 会话 Cookie 名前缀，后面拼接口 id 的摘要，避免不同目录互相覆盖。 */
    private static final String COOKIE_PREFIX = "GW_DIR_";

    private static final String TOKEN_VERSION = "v1";

    private static final int RSA_KEY_BITS = 2048;

    private static final int MAX_PAYLOAD_CHARS = 2048;

    private final SecureRandom random = new SecureRandom();

    private final byte[] sessionSecret = new byte[32];

    private volatile KeyPair keyPair;

    public DirectoryAuthService() {
        random.nextBytes(sessionSecret);
    }

    /** 下发给浏览器的 RSA 公钥（X.509/SPKI，Base64）。 */
    public String publicKeyBase64() {
        return Base64.getEncoder().encodeToString(keyPair().getPublic().getEncoded());
    }

    /** 解密前端 RSA 加密后的密码；任何失败都返回 400，避免把密码内容带回日志。 */
    public String decryptPassword(String payload) {
        String value = payload == null ? "" : payload.replaceAll("\\s", "");
        if (value.isEmpty()) {
            throw new GatewayException(400, "DIRECTORY_PASSWORD_REQUIRED", "密码不能为空");
        }
        if (value.length() > MAX_PAYLOAD_CHARS) {
            throw new GatewayException(400, "DIRECTORY_PASSWORD_INVALID", "密码密文格式非法");
        }
        try {
            Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
            OAEPParameterSpec spec = new OAEPParameterSpec(
                    "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
            cipher.init(Cipher.DECRYPT_MODE, keyPair().getPrivate(), spec);
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(value));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GatewayException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new GatewayException(400, "DIRECTORY_PASSWORD_INVALID",
                    "密码密文无法解密，请刷新登录页后重试");
        }
    }

    /** 用户名与密码是否匹配配置；使用常量时间比较，避免逐字节试探。 */
    public boolean credentialsMatch(DirectoryAuthDefinition auth, String username, String password) {
        if (auth == null || !auth.isConfigured() || username == null || password == null) {
            return false;
        }
        boolean userMatched = MessageDigest.isEqual(
                auth.getUsername().getBytes(StandardCharsets.UTF_8),
                username.getBytes(StandardCharsets.UTF_8));
        boolean passwordMatched = MessageDigest.isEqual(
                auth.getPassword().getBytes(StandardCharsets.UTF_8),
                password.getBytes(StandardCharsets.UTF_8));
        return userMatched && passwordMatched;
    }

    /** 当前请求的会话用户名；未登录、签名不符或已过期返回 null。 */
    public String sessionUser(HttpServletRequest request, String endpointId, DirectoryAuthDefinition auth) {
        if (auth == null || !auth.isConfigured()) {
            return null;
        }
        String token = cookieValue(request, cookieName(endpointId));
        if (token == null || token.isBlank()) {
            return null;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 4 || !TOKEN_VERSION.equals(parts[0])) {
            return null;
        }
        String expected = sign(parts[0] + "." + parts[1] + "." + parts[2]);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                parts[3].getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        long expiresAt;
        try {
            expiresAt = Long.parseLong(parts[2]);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (expiresAt * 1000L < System.currentTimeMillis()) {
            return null;
        }
        String username;
        try {
            username = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        return username.equals(auth.getUsername()) ? username : null;
    }

    /** 登录成功后写入会话 Cookie；path 限定在目录路由前缀内。 */
    public void writeSessionCookie(HttpServletResponse response,
                                   HttpServletRequest request,
                                   String endpointId,
                                   String username,
                                   DirectoryAuthDefinition auth,
                                   String path) {
        long ttlSeconds = Math.max(60L, Duration.ofMinutes(auth.getSessionTtlMinutes()).toSeconds());
        long expiresAt = System.currentTimeMillis() / 1000L + ttlSeconds;
        String payload = TOKEN_VERSION + "."
                + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(username.getBytes(StandardCharsets.UTF_8))
                + "." + expiresAt;
        String token = payload + "." + sign(payload);
        ResponseCookie cookie = ResponseCookie.from(cookieName(endpointId), token)
                .httpOnly(true)
                .sameSite("Strict")
                .path(cookiePath(path, request))
                .maxAge(Duration.ofSeconds(ttlSeconds))
                .secure(request.isSecure())
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** 退出登录：把同名 Cookie 置为过期。 */
    public void clearSessionCookie(HttpServletResponse response,
                                   HttpServletRequest request,
                                   String endpointId,
                                   String path) {
        ResponseCookie cookie = ResponseCookie.from(cookieName(endpointId), "")
                .httpOnly(true)
                .sameSite("Strict")
                .path(cookiePath(path, request))
                .maxAge(0)
                .secure(request.isSecure())
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** 由接口路由模板（必须以 /** 结尾）推导 Cookie 作用路径，例如 /share/** → /share。 */
    public String cookiePath(String endpointPath, HttpServletRequest request) {
        String pattern = endpointPath == null ? "" : endpointPath.trim();
        int wildcard = pattern.indexOf("**");
        if (wildcard >= 0) {
            pattern = pattern.substring(0, wildcard);
        }
        while (pattern.length() > 1 && pattern.endsWith("/")) {
            pattern = pattern.substring(0, pattern.length() - 1);
        }
        if (pattern.isEmpty() || !pattern.startsWith("/")) {
            return "/";
        }
        String contextPath = request == null ? "" : request.getContextPath();
        return contextPath == null || contextPath.isEmpty() ? pattern : contextPath + pattern;
    }

    public String cookieName(String endpointId) {
        String id = endpointId == null ? "" : endpointId;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 5; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i]));
            }
            return COOKIE_PREFIX + hex;
        } catch (Exception ex) {
            return COOKIE_PREFIX + Integer.toHexString(id.hashCode());
        }
    }

    private String cookieValue(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(sessionSecret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("目录会话签名失败", ex);
        }
    }

    private KeyPair keyPair() {
        KeyPair current = keyPair;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (keyPair == null) {
                keyPair = generateKeyPair();
            }
            return keyPair;
        }
    }

    private KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(RSA_KEY_BITS, random);
            return generator.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException("目录认证 RSA 密钥对生成失败", ex);
        }
    }
}
