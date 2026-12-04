package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.EndpointConfigLoader;
import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.core.GatewayRegistry;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.support.ConfigValidator;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import com.zhangfuxing.profileservice.gateway.support.YamlErrors;
import com.zhangfuxing.profileservice.gateway.support.YamlIssue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 管理台端点配置文件读写：只允许操作 {@code gateway.endpoint-files} 显式匹配到的文件，
 * 不支持任意路径输入。保存前先按「当前快照去掉目标文件 + 新内容」做整体校验，
 * 写入后立即 reload；reload 失败则回滚原文件。
 */
@Component
public class EndpointConfigFileService {

    private static final Logger log = LoggerFactory.getLogger(EndpointConfigFileService.class);

    private final GatewayProperties properties;

    private final ApplicationContext applicationContext;

    private final EndpointConfigLoader loader;

    private final ConfigValidator validator;

    private final GatewayRegistry registry;

    private final ReentrantLock writeLock = new ReentrantLock();

    public EndpointConfigFileService(GatewayProperties properties,
                                     ApplicationContext applicationContext,
                                     EndpointConfigLoader loader,
                                     ConfigValidator validator,
                                     GatewayRegistry registry) {
        this.properties = properties;
        this.applicationContext = applicationContext;
        this.loader = loader;
        this.validator = validator;
        this.registry = registry;
    }

    public List<ConfigFileInfo> list() {
        List<ConfigFileInfo> files = new ArrayList<>();
        for (Resource resource : resources()) {
            files.add(info(resource));
        }
        return files;
    }

    public ConfigFileContent read(String name) {
        Resource resource = find(name);
        try {
            return new ConfigFileContent(
                    EndpointConfigLoader.sourceName(resource),
                    description(resource),
                    writablePath(resource) != null,
                    new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new GatewayException(500, "CONFIG_FILE_READ_FAILED",
                    "读取配置文件失败: " + name + " -> " + ex.getMessage());
        }
    }

    public ValidationResult validate(String name, String content) {
        find(name);
        try {
            com.zhangfuxing.profileservice.gateway.model.EndpointFile parsedFile =
                    loader.parseContent(content, name);
            List<EndpointDefinition> parsed = parsedFile.getEndpoints();
            List<EndpointDefinition> combined = new ArrayList<>();
            GatewayRegistry.Snapshot snapshot = registry.snapshot();
            for (EndpointDefinition endpoint : snapshot.endpoints()) {
                if (!name.equals(snapshot.endpointSources().get(endpoint.getId()))) {
                    combined.add(endpoint);
                }
            }
            combined.addAll(parsed);
            // 本文件新声明的数据源覆盖同名旧声明，这样「改 URL 再保存」能通过校验。
            List<com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition> datasources =
                    new ArrayList<>(snapshot.datasources());
            for (com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition datasource
                    : parsedFile.getDatasources()) {
                String datasourceName = datasource == null ? null : datasource.getName();
                datasources.removeIf(existing -> existing != null
                        && existing.getName() != null
                        && existing.getName().equals(datasourceName));
                datasources.add(datasource);
            }
            List<String> errors = validator.validate(combined, datasources);
            List<String> ids = new ArrayList<>();
            for (EndpointDefinition endpoint : parsed) {
                if (endpoint != null && endpoint.getId() != null) {
                    ids.add(endpoint.getId());
                }
            }
            return new ValidationResult(errors.isEmpty(), parsed.size(), ids, errors, List.of());
        } catch (Exception ex) {
            // 语法/绑定错误翻译成「第 N 行第 M 列」的中文提示，前端据此在编辑器里定位到出错行。
            YamlIssue issue = YamlErrors.describe(ex, content);
            return new ValidationResult(false, 0, List.of(), List.of(issue.summary()), List.of(issue));
        }
    }

    public SaveResult save(String name, String content) {
        writeLock.lock();
        try {
            Resource resource = find(name);
            Path target = writablePath(resource);
            if (target == null) {
                throw new GatewayException(409, "CONFIG_FILE_READONLY",
                        "该配置文件不是可写磁盘文件（classpath/jar 内资源只读）: " + name);
            }
            ValidationResult validation = validate(name, content);
            if (!validation.valid()) {
                throw new GatewayException(400, "CONFIG_FILE_INVALID",
                        "配置校验失败: " + String.join("；", validation.errors()));
            }

            byte[] original = Files.readAllBytes(target);
            backup(target, original);
            writeAtomically(target, content.getBytes(StandardCharsets.UTF_8));
            try {
                GatewayRegistry.Snapshot snapshot = registry.reload();
                return new SaveResult(true, snapshot.endpoints().size(),
                        snapshot.loadMillis(), snapshot.warnings(), "");
            } catch (Exception ex) {
                log.error("配置文件写入后 reload 失败，回滚 {}: {}", target, ex.getMessage());
                writeAtomically(target, original);
                try {
                    registry.reload();
                } catch (Exception rollbackEx) {
                    log.error("回滚后 reload 仍失败: {}", rollbackEx.getMessage());
                }
                throw new GatewayException(500, "CONFIG_RELOAD_FAILED",
                        "文件已回滚，reload 失败: " + ex.getMessage());
            }
        } catch (IOException ex) {
            throw new GatewayException(500, "CONFIG_FILE_WRITE_FAILED",
                    "写入配置文件失败: " + ex.getMessage());
        } finally {
            writeLock.unlock();
        }
    }

    public List<ConfigHistoryEntry> history(String name) {
        Path target = writableTarget(name);
        if (target == null) {
            return List.of();
        }
        Path dir = historyDir(target);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<ConfigHistoryEntry> entries = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            stream.filter(path -> path.getFileName().toString().endsWith(".yml"))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .forEach(path -> entries.add(historyEntry(name, path)));
        } catch (IOException ex) {
            throw new GatewayException(500, "CONFIG_HISTORY_READ_FAILED",
                    "读取配置历史失败: " + ex.getMessage());
        }
        return entries;
    }

    public ConfigHistoryContent historyContent(String name, String id) {
        Path target = writableTarget(name);
        if (target == null) {
            throw new GatewayException(404, "CONFIG_HISTORY_NOT_FOUND",
                    "该配置文件没有可回滚的磁盘历史: " + name);
        }
        Path snapshot = historySnapshot(target, id);
        if (!Files.isRegularFile(snapshot)) {
            throw new GatewayException(404, "CONFIG_HISTORY_NOT_FOUND",
                    "配置历史不存在: " + id);
        }
        try {
            return new ConfigHistoryContent(name, id,
                    Instant.ofEpochMilli(Files.getLastModifiedTime(snapshot).toMillis()).toString(),
                    new String(Files.readAllBytes(snapshot), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new GatewayException(500, "CONFIG_HISTORY_READ_FAILED",
                    "读取配置历史失败: " + ex.getMessage());
        }
    }

    /** 回滚到指定历史版本；回滚前会把当前版本也备份一份，因此回滚本身可撤销。 */
    public SaveResult rollback(String name, String id) {
        ConfigHistoryContent snapshot = historyContent(name, id);
        return save(name, snapshot.content());
    }

    private Path writableTarget(String name) {
        return writablePath(find(name));
    }

    private void backup(Path target, byte[] original) {
        Path dir = historyDir(target);
        try {
            Files.createDirectories(dir);
            String id = Instant.now().toEpochMilli() + "-" + UUID.randomUUID().toString().substring(0, 8);
            Files.write(dir.resolve(id + ".yml"), original);
            prune(dir);
        } catch (IOException ex) {
            log.warn("写入配置历史失败，本次保存继续进行: {} -> {}", target, ex.getMessage());
        }
    }

    private void prune(Path dir) throws IOException {
        try (var stream = Files.list(dir)) {
            List<Path> snapshots = stream
                    .filter(path -> path.getFileName().toString().endsWith(".yml"))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()))
                    .toList();
            for (int i = 0; i < snapshots.size() - 100; i++) {
                Files.deleteIfExists(snapshots.get(i));
            }
        }
    }

    private ConfigHistoryEntry historyEntry(String name, Path snapshot) {
        try {
            byte[] bytes = Files.readAllBytes(snapshot);
            String id = snapshot.getFileName().toString().replaceFirst("\\.yml$", "");
            return new ConfigHistoryEntry(id, name,
                    Instant.ofEpochMilli(Files.getLastModifiedTime(snapshot).toMillis()).toString(),
                    bytes.length, sha256(bytes));
        } catch (IOException ex) {
            throw new GatewayException(500, "CONFIG_HISTORY_READ_FAILED",
                    "读取配置历史失败: " + ex.getMessage());
        }
    }

    private Path historySnapshot(Path target, String id) {
        if (id == null || !id.matches("[A-Za-z0-9-]+")) {
            throw new GatewayException(400, "CONFIG_HISTORY_INVALID_ID", "配置历史 ID 非法: " + id);
        }
        return historyDir(target).resolve(id + ".yml").normalize();
    }

    private Path historyDir(Path target) {
        return target.getParent().resolve(".config-history").resolve(target.getFileName().toString());
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            return "";
        }
    }

    private List<Resource> resources() {
        List<Resource> resources = new ArrayList<>();
        for (String location : properties.getEndpointFiles()) {
            if (location == null || location.isBlank()) {
                continue;
            }
            try {
                resources.addAll(Arrays.asList(applicationContext.getResources(location.trim())));
            } catch (IOException ex) {
                throw new GatewayException(500, "CONFIG_FILE_RESOLVE_FAILED",
                        "解析接口文件位置失败: " + location + " -> " + ex.getMessage());
            }
        }
        resources.sort(Comparator.comparing(EndpointConfigLoader::sourceName));
        return resources;
    }

    private Resource find(String name) {
        List<Resource> matches = new ArrayList<>();
        for (Resource resource : resources()) {
            if (name.equals(EndpointConfigLoader.sourceName(resource))) {
                matches.add(resource);
            }
        }
        if (matches.isEmpty()) {
            throw new GatewayException(404, "CONFIG_FILE_NOT_FOUND", "接口配置文件不存在: " + name);
        }
        if (matches.size() > 1) {
            throw new GatewayException(409, "CONFIG_FILE_AMBIGUOUS",
                    "存在多个同名接口配置文件，无法确定目标: " + name);
        }
        return matches.get(0);
    }

    private ConfigFileInfo info(Resource resource) {
        long size = 0;
        long lastModified = 0;
        try {
            size = resource.contentLength();
            lastModified = resource.lastModified();
        } catch (IOException ex) {
            log.debug("读取文件元信息失败: {}", resource.getDescription());
        }
        return new ConfigFileInfo(
                EndpointConfigLoader.sourceName(resource),
                description(resource),
                writablePath(resource) != null,
                size,
                lastModified <= 0 ? "" : Instant.ofEpochMilli(lastModified).toString());
    }

    private String description(Resource resource) {
        Path path = writablePath(resource);
        return path == null ? resource.getDescription() : path.toString();
    }

    private Path writablePath(Resource resource) {
        if (!(resource instanceof FileSystemResource fileSystemResource)) {
            return null;
        }
        try {
            Path path = Path.of(fileSystemResource.getPath()).toAbsolutePath().normalize();
            return Files.isRegularFile(path) && Files.isWritable(path) ? path : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private void writeAtomically(Path target, byte[] content) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, content);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                // Windows 下目标文件被短暂占用时原子替换可能失败，退回非原子替换；失败仍会回滚原内容。
                log.debug("原子替换失败，退回普通替换: {} -> {}", temp, target);
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public record ConfigFileInfo(String name,
                                 String path,
                                 boolean writable,
                                 long size,
                                 String lastModified) {
    }

    public record ConfigFileContent(String name,
                                    String path,
                                    boolean writable,
                                    String content) {
    }

    public record ValidationResult(boolean valid,
                                   int endpointCount,
                                   List<String> endpointIds,
                                   List<String> errors,
                                   List<YamlIssue> issues) {
    }

    public record SaveResult(boolean saved,
                             int endpointCount,
                             long loadMillis,
                             List<String> warnings,
                             String message) {
    }

    public record ConfigHistoryEntry(String id,
                                     String file,
                                     String createdAt,
                                     long size,
                                     String sha256) {
    }

    public record ConfigHistoryContent(String file,
                                       String id,
                                       String createdAt,
                                       String content) {
    }
}
