package com.zhangfuxing.profileservice.filetransfer.config;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 配置文件敏感项的加解密内核。
 *
 * <p><b>为什么用对称加密</b>：这些值服务端在运行时必须拿到原值——API Key 要参与比对，
 * 数据库密码要交给驱动，签名密钥要参与 HMAC 计算。只有「不需要还原」的凭据（比如用户密码）
 * 才轮得到单向哈希。所以这里能做的只是「让配置文件单独泄露时不至于连钥匙一起交出去」，
 * 主密码必须从环境变量 / 启动参数 / 独立密钥文件来，不能和密文躺在同一个文件里。</p>
 *
 * <p><b>格式</b>：{@code ENC(v1:<base64url(salt|iv|ciphertext+tag)>)}。带版本号是为了将来换算法
 * 时能同时认新旧两种密文；用 base64url 无填充是为了塞进 YAML 时不需要转义、不会被截断。</p>
 *
 * <p><b>算法</b>：PBKDF2(HMAC-SHA256, 12 万次) 从主密码派生 256 位密钥，AES-256-GCM 加密。
 * GCM 自带完整性校验：密文被改一个字节、或者主密码不对，解密都会直接失败，
 * 不会解出一段看似正常的乱码当成 API Key 用。</p>
 *
 * <p>本类只依赖 JDK，不引 Spring：命令行工具 {@link SecretTool} 要能在
 * {@code java -cp target/classes} 下直接跑，不需要整个应用上下文。</p>
 */
public final class SecretCipher {

    /** 密文标记前缀，配置里以它开头的值才会被解密 */
    public static final String PREFIX = "ENC(";

    /** 密文标记后缀 */
    private static final String SUFFIX = ")";

    /** 当前密文版本，将来换算法时递增，解密端按前缀分流 */
    private static final String SCHEME = "v1";

    /** 口令派生算法：PBKDF2 + HMAC-SHA256 */
    private static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";

    /**
     * 派生迭代次数。
     *
     * <p>12 万次是「启动时解三五项配置不会明显变慢」与「暴力猜主密码足够贵」之间的折中：
     * 单个值约 30~50ms，10 个值 0.3~0.5s，一次性成本可以接受。</p>
     */
    private static final int ITERATIONS = 120_000;

    /** 盐长度（字节），每个密文独立随机 */
    private static final int SALT_BYTES = 16;

    /** GCM 推荐 IV 长度（字节） */
    private static final int IV_BYTES = 12;

    /** GCM 认证标签长度（位） */
    private static final int TAG_BITS = 128;

    /** AES 密钥长度（位） */
    private static final int KEY_BITS = 256;

    /** 主密码最短长度：太短的口令 PBKDF2 也救不回来 */
    private static final int MIN_MASTER_LENGTH = 8;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Base64.Encoder B64_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private static final Base64.Decoder B64_DECODER = Base64.getUrlDecoder();

    private SecretCipher() {
    }

    /**
     * 判断一个配置值是不是密文。
     *
     * @param value 配置原值，可为 null
     * @return true 表示以 {@code ENC(} 开头、需要解密
     */
    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX) && value.endsWith(SUFFIX);
    }

    /**
     * 加密。
     *
     * @param plain  明文
     * @param master 主密码
     * @return 形如 {@code ENC(v1:...)} 的密文，可直接写进 YAML
     * @throws IllegalArgumentException 明文为空或主密码太短
     */
    public static String encrypt(String plain, char[] master) {
        if (plain == null) {
            throw new IllegalArgumentException("明文不能为 null");
        }
        requireMaster(master);
        byte[] salt = randomBytes(SALT_BYTES);
        byte[] iv = randomBytes(IV_BYTES);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(master, salt), new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));

            byte[] payload = new byte[salt.length + iv.length + cipherText.length];
            System.arraycopy(salt, 0, payload, 0, salt.length);
            System.arraycopy(iv, 0, payload, salt.length, iv.length);
            System.arraycopy(cipherText, 0, payload, salt.length + iv.length, cipherText.length);
            return PREFIX + SCHEME + ":" + B64_ENCODER.encodeToString(payload) + SUFFIX;
        } catch (GeneralSecurityException e) {
            // 只有算法缺失或 JDK 被裁剪才会走到这里，属于环境问题而不是用法问题
            throw new IllegalStateException("加密失败（当前 JDK 是否支持 AES-256/GCM？）: " + e.getMessage(), e);
        }
    }

    /**
     * 解密。
     *
     * @param wrapped 形如 {@code ENC(v1:...)} 的密文
     * @param master  主密码
     * @return 明文
     * @throws IllegalArgumentException 格式不对
     * @throws IllegalStateException    主密码不对、密文被篡改，或 JDK 不支持该算法
     */
    public static String decrypt(String wrapped, char[] master) {
        requireMaster(master);
        if (!isEncrypted(wrapped)) {
            throw new IllegalArgumentException("不是密文格式（应以 ENC( 开头、以 ) 结尾）");
        }
        String body = wrapped.substring(PREFIX.length(), wrapped.length() - SUFFIX.length());
        int colon = body.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("密文缺少版本号：期望 ENC(v1:...)");
        }
        String scheme = body.substring(0, colon);
        if (!SCHEME.equals(scheme)) {
            throw new IllegalArgumentException("不认识的密文版本: " + scheme + "（当前支持 " + SCHEME + "）");
        }
        byte[] payload;
        try {
            payload = B64_DECODER.decode(body.substring(colon + 1));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("密文不是合法的 base64url，可能被截断或粘贴时混入了换行");
        }
        int headerLength = SALT_BYTES + IV_BYTES;
        // 至少要有 salt + iv + 一个空明文对应的 tag
        if (payload.length <= headerLength + TAG_BITS / 8) {
            throw new IllegalArgumentException("密文长度不足，可能被截断");
        }
        byte[] salt = Arrays.copyOfRange(payload, 0, SALT_BYTES);
        byte[] iv = Arrays.copyOfRange(payload, SALT_BYTES, headerLength);
        byte[] cipherText = Arrays.copyOfRange(payload, headerLength, payload.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(master, salt), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            // GCM 校验失败只有两种原因：主密码不对，或者密文被改过。不区分，避免给出猜解的线索
            throw new IllegalStateException("解密失败：主密码不正确，或密文已损坏", e);
        }
    }

    /**
     * 由主密码与盐派生 AES 密钥。
     *
     * @param master 主密码
     * @param salt   每个密文独立的随机盐
     * @return 256 位 AES 密钥
     */
    private static SecretKey deriveKey(char[] master, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(master, salt, ITERATIONS, KEY_BITS);
        try {
            byte[] raw = SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).getEncoded();
            try {
                return new SecretKeySpec(raw, "AES");
            } finally {
                // 派生出的字节用完就抹掉，别留在堆里等 GC
                Arrays.fill(raw, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }

    /**
     * 生成指定长度的随机字节（盐与 IV）。
     *
     * @param length 字节数
     * @return 随机字节
     */
    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    /**
     * 校验主密码长度。
     *
     * <p>这里只拦「明显不可能安全」的短口令。真正的强度要求应该由运维的密钥管理制度保证，
     * 代码里加一堆复杂度规则只会让人把密码写在便利贴上。</p>
     *
     * @param master 主密码
     */
    private static void requireMaster(char[] master) {
        if (master == null || master.length < MIN_MASTER_LENGTH) {
            throw new IllegalArgumentException("主密码太短，至少 " + MIN_MASTER_LENGTH + " 个字符");
        }
    }
}
