package com.zhangfuxing.profileservice.transfermodule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文件型数据库目录创建的单测。
 *
 * <p>这条逻辑原来挂在 {@code EnvironmentPostProcessor} 上，融合后改为建池前显式调用；
 * 边界（内存库、非文件库、URL 参数、空地址）必须逐个覆盖，否则首次部署时才会炸。</p>
 */
class TransferPathsTest {

    @TempDir
    Path temp;

    @Test
    void createsParentDirectoryForSqlite() {
        Path db = temp.resolve("nested/dir/meta.db");

        TransferPaths.ensureDatabaseDirectory("jdbc:sqlite:" + db);

        assertTrue(Files.isDirectory(db.getParent()), "SQLite 库文件的父目录应已创建");
    }

    @Test
    void stripsSqliteQueryParametersBeforeCreatingDirectory() {
        Path db = temp.resolve("with-params/meta.db");

        TransferPaths.ensureDatabaseDirectory("jdbc:sqlite:" + db + "?busy_timeout=5000");

        assertTrue(Files.isDirectory(db.getParent()), "带 ? 参数的地址应只取文件路径部分");
    }

    @Test
    void createsParentDirectoryForH2FileDatabase() {
        Path db = temp.resolve("h2/data/meta");

        TransferPaths.ensureDatabaseDirectory("jdbc:h2:file:" + db + ";MODE=PostgreSQL");

        assertTrue(Files.isDirectory(db.getParent()), "H2 文件库的分号参数应被截掉");
    }

    @Test
    void ignoresMemoryDatabase() {
        assertDoesNotThrow(() -> TransferPaths.ensureDatabaseDirectory("jdbc:sqlite::memory:"));
    }

    @Test
    void ignoresNonFileDatabase() {
        assertDoesNotThrow(() -> TransferPaths.ensureDatabaseDirectory("jdbc:postgresql://127.0.0.1:5432/commons"));
    }

    @Test
    void rejectsBlankUrl() {
        assertThrows(IllegalStateException.class, () -> TransferPaths.ensureDatabaseDirectory(" "));
    }
}
