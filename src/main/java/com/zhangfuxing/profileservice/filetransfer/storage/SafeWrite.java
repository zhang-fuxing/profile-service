package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * 落盘相关的公共安全动作。单文件上传与超大文件分片上传必须共用同一套实现，
 * 否则很容易出现「小文件防住了、大文件没防住」的漏洞。
 */
public final class SafeWrite {

    private SafeWrite() {
    }

    /**
     * 父目录链路里不允许出现符号链接，防止有人预先放一个指向安全目录外的链接来绕过校验。
     */
    public static void assertNoSymlink(Path base, Path parent) {
        Path current = parent;
        while (current != null && current.startsWith(base) && !current.equals(base)) {
            if (Files.isSymbolicLink(current)) {
                throw new BizException(40007, "路径中存在符号链接，拒绝写入: " + current);
            }
            current = current.getParent();
        }
    }

    /**
     * 原子移动；跨分区时退化为「先挪到目标同目录的隐藏名，再改名」，尽量缩短暴露窗口。
     */
    public static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Path sibling = target.resolveSibling(
                    "." + target.getFileName() + "." + UUID.randomUUID() + ".tmp");
            Files.move(source, sibling, StandardCopyOption.REPLACE_EXISTING);
            Files.move(sibling, target, StandardCopyOption.ATOMIC_MOVE);
        }
    }
}
