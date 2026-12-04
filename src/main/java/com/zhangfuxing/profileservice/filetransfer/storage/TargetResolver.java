package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.enums.OverwritePolicy;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 同名冲突决策，单文件上传与分片上传共用。
 */
@Component
public class TargetResolver {

    private static final int MAX_RENAME_ATTEMPTS = 1000;

    /**
     * @return 最终要写入的路径；返回 null 表示按 skip 策略跳过
     */
    public Path resolve(Path target, OverwritePolicy policy) {
        if (!Files.exists(target)) {
            return target;
        }
        return switch (policy) {
            case OVERWRITE -> target;
            case SKIP -> null;
            case FAIL -> throw new BizException(40901, "目标文件已存在: " + target.getFileName());
            case RENAME -> nextAvailable(target);
        };
    }

    /** a.txt -> a(1).txt -> a(2).txt ... */
    public Path nextAvailable(Path target) {
        String name = target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i <= MAX_RENAME_ATTEMPTS; i++) {
            Path candidate = target.resolveSibling(base + "(" + i + ")" + ext);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new BizException(40902, "同名文件过多，无法自动改名: " + name);
    }
}
