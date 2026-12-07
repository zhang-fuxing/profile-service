package com.zhangfuxing.profileservice.transfermodule;

import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 文件传输模块的路径工具。
 *
 * <p>只做一件事：在创建连接池之前，把文件型数据库（SQLite / H2）的库文件目录建出来。
 * 驱动不会自动创建父目录，首次部署时 JDBC 会直接报「路径不存在」。</p>
 *
 * <p>为什么不用 {@code EnvironmentPostProcessor}：融合进主应用后，扩展点是否被 Boot 4 加载
 * 取决于 {@code spring.factories} 的兼容性；而建目录的时机本来就只需要「在 DataSource 创建之前」，
 * 放在配置类里调用既确定又少一层隐式机制。</p>
 */
public final class TransferPaths {

    private static final String SQLITE_PREFIX = "jdbc:sqlite:";
    private static final String H2_FILE_PREFIX = "jdbc:h2:file:";

    private TransferPaths() {
    }

    /**
     * 从 JDBC 地址推导出库文件路径，并创建其父目录。
     *
     * @param jdbcUrl 形如 {@code jdbc:sqlite:./data/transfer/meta.db} 的地址
     * @throws IllegalStateException 地址为空或目录无法创建时抛出，直接让启动失败
     */
    public static void ensureDatabaseDirectory(String jdbcUrl) {
        if (!StringUtils.hasText(jdbcUrl)) {
            throw new IllegalStateException("transfer.datasource.url 未配置");
        }
        String filePath = filePathOf(jdbcUrl);
        if (filePath == null || filePath.isBlank() || ":memory:".equals(filePath)) {
            return;
        }
        Path parent;
        try {
            parent = Paths.get(filePath).toAbsolutePath().getParent();
        } catch (Exception e) {
            // Windows 上非法字符会在这里抛出，直接给出可定位的信息
            throw new IllegalStateException("无法解析数据库路径: " + filePath, e);
        }
        if (parent == null) {
            return;
        }
        try {
            Files.createDirectories(parent);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建数据库目录: " + parent, e);
        }
    }

    /**
     * 提取文件型数据库的纯文件路径；非文件型地址返回 {@code null}。
     */
    private static String filePathOf(String jdbcUrl) {
        String path;
        if (jdbcUrl.startsWith(SQLITE_PREFIX)) {
            path = jdbcUrl.substring(SQLITE_PREFIX.length());
        } else if (jdbcUrl.startsWith(H2_FILE_PREFIX)) {
            path = jdbcUrl.substring(H2_FILE_PREFIX.length());
        } else {
            return null;
        }
        // SQLite 用 ? 带参数，H2 用 ; 带参数，都要截掉
        int cut = path.length();
        int question = path.indexOf('?');
        int semicolon = path.indexOf(';');
        if (question >= 0) {
            cut = Math.min(cut, question);
        }
        if (semicolon >= 0) {
            cut = Math.min(cut, semicolon);
        }
        return path.substring(0, cut);
    }
}
