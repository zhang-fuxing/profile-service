package com.zhangfuxing.profileservice.filetransfer.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 整文件 SHA-256 计算。
 *
 * <p>只负责「服务端亲自读盘算出来」的那一种哈希——这是秒传信任链的根：
 * 只有本类算出来的值才允许作为秒传源的内容凭据，客户端报的哈希一律只当校验目标。</p>
 */
public final class Hashing {

    private static final int BUFFER_SIZE = 256 * 1024;

    private Hashing() {
    }

    public static String sha256Of(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
