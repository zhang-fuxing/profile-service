package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把磁盘水位接进健康检查，让负载均衡自己摘节点。
 *
 * <p>分级不是"好看"：超过告警线还应该继续接流量（只是要告警），
 * 超过拒绝线就必须让上游把流量调走，否则每个请求都会拿到 507。</p>
 */
@Slf4j
@Component("storageDisk")
public class DiskHealthIndicator implements HealthIndicator {

    private final DiskGuard diskGuard;
    private final StorageRegistry registry;
    private final FileStorageProperties properties;

    public DiskHealthIndicator(DiskGuard diskGuard, StorageRegistry registry,
                               FileStorageProperties properties) {
        this.diskGuard = diskGuard;
        this.registry = registry;
        this.properties = properties;
    }

    @Override
    public Health health() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("warnRatio", properties.getDisk().getWarnRatio());
        details.put("rejectRatio", properties.getDisk().getRejectRatio());
        details.put("minFreeBytes", properties.getDisk().getMinFreeBytes().toBytes());

        DiskGuard.Level worst = DiskGuard.Level.OK;
        Map<String, Object> volumes = new LinkedHashMap<>();
        for (StorageRegistry.RootEntry root : registry.all()) {
            DiskGuard.Usage usage = diskGuard.usageOf(root.realPath());
            DiskGuard.Level level = diskGuard.level(root.realPath());
            if (level.ordinal() > worst.ordinal()) {
                worst = level;
            }
            volumes.put(root.id(), describe(usage, level));
        }
        DiskGuard.Usage tempUsage = diskGuard.usageOf(registry.tempDir());
        DiskGuard.Level tempLevel = diskGuard.level(registry.tempDir());
        if (tempLevel.ordinal() > worst.ordinal()) {
            worst = tempLevel;
        }
        volumes.put("temp", describe(tempUsage, tempLevel));
        details.put("volumes", volumes);

        return switch (worst) {
            case REJECT -> Health.down().withDetails(details).build();
            case WARN -> Health.outOfService().withDetails(details).build();
            case OK -> Health.up().withDetails(details).build();
        };
    }

    private Map<String, Object> describe(DiskGuard.Usage usage, DiskGuard.Level level) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("level", level.name());
        if (usage != null) {
            item.put("totalBytes", usage.total());
            item.put("usableBytes", usage.usable());
            item.put("usedPercent", Math.round(usage.usedRatio() * 1000) / 10.0);
            item.put("path", usage.path());
        }
        return item;
    }

    /** 便于测试：某个目录当前等级 */
    public DiskGuard.Level levelOf(Path dir) {
        return diskGuard.level(dir);
    }
}
