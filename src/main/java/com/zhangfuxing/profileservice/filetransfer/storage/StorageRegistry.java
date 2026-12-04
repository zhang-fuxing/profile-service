package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 安全目录注册表。
 *
 * <p>启动时完成全部校验并缓存 {@code toRealPath()} 后的真实路径，运行期只做字符串拼接与
 * 前缀判断，避免每次请求重复解析符号链接。任何一项校验失败都直接让应用启动失败，
 * 而不是等到线上第一次上传才暴露。</p>
 */
@Slf4j
@Component
public class StorageRegistry {

    private final FileStorageProperties properties;
    private final Map<String, RootEntry> roots = new LinkedHashMap<>();
    private Path tempDir;

    public StorageRegistry(FileStorageProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void init() throws IOException {
        if (!StringUtils.hasText(properties.getTempDir())) {
            throw new IllegalStateException("file.storage.temp-dir 未配置");
        }
        Path temp = Paths.get(properties.getTempDir()).toAbsolutePath().normalize();
        Files.createDirectories(temp);
        this.tempDir = temp.toRealPath();

        if (properties.getSafeRoots() == null || properties.getSafeRoots().isEmpty()) {
            throw new IllegalStateException("file.storage.safe-roots 未配置，服务无可用落点");
        }

        Map<String, RootEntry> built = new LinkedHashMap<>();
        for (FileStorageProperties.SafeRoot cfg : properties.getSafeRoots()) {
            if (!StringUtils.hasText(cfg.getId())) {
                throw new IllegalStateException("安全目录缺少 id: " + cfg);
            }
            if (!StringUtils.hasText(cfg.getPath())) {
                throw new IllegalStateException("安全目录缺少 path: " + cfg.getId());
            }
            Path raw = Paths.get(cfg.getPath());
            if (!raw.isAbsolute()) {
                throw new IllegalStateException("安全目录必须是绝对路径: " + cfg.getId() + "=" + cfg.getPath());
            }
            Files.createDirectories(raw);
            Path real = raw.toRealPath();
            if (!Files.isDirectory(real)) {
                throw new IllegalStateException("安全目录不是目录: " + real);
            }
            if (!Files.isWritable(real)) {
                throw new IllegalStateException("安全目录不可写: " + real);
            }
            if (tempDir.startsWith(real)) {
                throw new IllegalStateException("temp-dir 不能位于安全目录内: " + tempDir);
            }
            if (built.containsKey(cfg.getId())) {
                throw new IllegalStateException("安全目录 id 重复: " + cfg.getId());
            }
            built.put(cfg.getId(), new RootEntry(cfg, real, toExtSet(cfg.getAllowedExt())));
            log.info("注册安全目录 [{}] {} -> {}", cfg.getId(), cfg.getName(), real);
        }

        // 禁止互相嵌套，否则「文件属于哪个根」有歧义，越界判断也会失效
        List<RootEntry> list = new ArrayList<>(built.values());
        for (int i = 0; i < list.size(); i++) {
            for (int j = i + 1; j < list.size(); j++) {
                Path a = list.get(i).realPath();
                Path b = list.get(j).realPath();
                if (a.startsWith(b) || b.startsWith(a)) {
                    throw new IllegalStateException("安全目录不能互相嵌套: " + a + " <-> " + b);
                }
            }
        }
        this.roots.clear();
        this.roots.putAll(built);
        log.info("安全目录初始化完成，共 {} 个，临时区 {}", roots.size(), tempDir);
    }

    private Set<String> toExtSet(List<String> exts) {
        Set<String> set = new LinkedHashSet<>();
        if (exts != null) {
            for (String ext : exts) {
                if (StringUtils.hasText(ext)) {
                    set.add(ext.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\.", ""));
                }
            }
        }
        return set;
    }

    public Path tempDir() {
        return tempDir;
    }

    public RootEntry require(String rootId) {
        RootEntry entry = roots.get(rootId);
        if (entry == null) {
            throw new com.zhangfuxing.profileservice.filetransfer.common.BizException("未知的安全目录: " + rootId);
        }
        return entry;
    }

    public Collection<RootEntry> all() {
        return roots.values();
    }

    public record RootEntry(FileStorageProperties.SafeRoot config, Path realPath, Set<String> allowedExt) {

        public String id() {
            return config.getId();
        }

        public String name() {
            return config.getName();
        }

        /** 扩展名白名单校验，空集合表示不限制 */
        public boolean accept(String fileName) {
            if (allowedExt.isEmpty()) {
                return true;
            }
            int dot = fileName.lastIndexOf('.');
            if (dot < 0 || dot == fileName.length() - 1) {
                return false;
            }
            return allowedExt.contains(fileName.substring(dot + 1).toLowerCase(Locale.ROOT));
        }
    }
}
