package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 磁盘水位守卫。
 *
 * <p>写满磁盘的后果不是"这次写失败"：元数据库、日志、临时目录通常都在同一个卷上，
 * 写满之后服务会以各种方式假死（SQLite 写不进去、日志刷不动、连健康检查都返回不了）。
 * 所以在写入前按水位直接拒绝，比事后救火便宜得多。</p>
 *
 * <p>用量查询按文件系统缓存（默认 5 秒）：几百 GB 上传会发出上万个分片请求，
 * 每片都调一次 {@code FileStore} 是没必要也不便宜的系统调用。</p>
 */
@Slf4j
@Component
public class DiskGuard {

    /** 水位等级：正常 / 只告警 / 拒绝写入 */
    public enum Level {
        OK, WARN, REJECT
    }

    /**
     * 一次磁盘用量的快照。
     *
     * @param store   文件系统标识，同卷的目录共用一个
     * @param path    采样用的目录
     * @param total   总容量
     * @param usable  可用空间
     * @param usedRatio 已用比例（0~1）
     */
    public record Usage(String store, String path, long total, long usable, double usedRatio) {

        public long used() {
            return total - usable;
        }
    }

    private final FileStorageProperties properties;
    /** key 为文件系统标识，value 带过期时间 */
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public DiskGuard(FileStorageProperties properties) {
        this.properties = properties;
    }

    /**
     * 写入前校验。
     *
     * @param target 本次要写入的目录（不存在时向上找已存在的父目录）
     * @param needed 本次预计需要的字节数，未知传 0 —— 只按水位判断
     */
    public void assertWritable(Path target, long needed) {
        if (!properties.getDisk().isEnabled()) {
            return;
        }
        Usage usage = usageOf(target);
        if (usage == null) {
            // 查不到用量（权限、非常规文件系统）时不要卡的太死，交给真实写入报错
            log.debug("无法获取磁盘用量，跳过水位检查: {}", target);
            return;
        }
        double rejectRatio = properties.getDisk().getRejectRatio();
        long minFree = properties.getDisk().getMinFreeBytes().toBytes();
        boolean ratioExceeded = rejectRatio > 0 && usage.usedRatio() >= rejectRatio;
        boolean freeExceeded = minFree > 0 && usage.usable() - needed < minFree;
        if (ratioExceeded || freeExceeded) {
            String demand = needed > 0 ? "本次需要 " + human(needed) + "，" : "";
            throw new BizException(50700, String.format(
                    "磁盘空间不足，已拒绝写入：当前可用 %s，%s拒绝线 使用率 %.1f%%（当前 %.1f%%）、最少保留 %s",
                    human(usage.usable()), demand, rejectRatio * 100, usage.usedRatio() * 100,
                    human(minFree)));
        }
    }

    /** 只按水位判断是否已到告警线（供健康检查用） */
    public Level level(Path dir) {
        if (!properties.getDisk().isEnabled()) {
            return Level.OK;
        }
        Usage usage = usageOf(dir);
        if (usage == null) {
            return Level.OK;
        }
        double rejectRatio = properties.getDisk().getRejectRatio();
        double warnRatio = properties.getDisk().getWarnRatio();
        long minFree = properties.getDisk().getMinFreeBytes().toBytes();
        if ((rejectRatio > 0 && usage.usedRatio() >= rejectRatio)
                || (minFree > 0 && usage.usable() < minFree)) {
            return Level.REJECT;
        }
        if (warnRatio > 0 && usage.usedRatio() >= warnRatio) {
            return Level.WARN;
        }
        return Level.OK;
    }

    /** 查目录所在文件系统的用量，带缓存；目录不存在时向上找已存在的祖先 */
    public Usage usageOf(Path dir) {
        Path probe = existingAncestor(dir);
        if (probe == null) {
            return null;
        }
        try {
            FileStore store = Files.getFileStore(probe);
            String key = store.name() + "|" + store.type();
            long now = System.currentTimeMillis();
            Cached cached = cache.get(key);
            if (cached != null && cached.expireAt > now) {
                return cached.usage;
            }
            long total = store.getTotalSpace();
            long usable = store.getUsableSpace();
            double ratio = total <= 0 ? 0 : 1.0 - (double) usable / total;
            Usage usage = new Usage(store.name(), probe.toString(), total, usable, Math.max(0, ratio));
            long ttl = Math.max(1, properties.getDisk().getCacheSeconds()) * 1000L;
            cache.put(key, new Cached(usage, now + ttl));
            return usage;
        } catch (IOException e) {
            log.debug("读取磁盘用量失败 {}: {}", probe, e.getMessage());
            return null;
        }
    }

    private Path existingAncestor(Path dir) {
        Path current = dir;
        while (current != null) {
            if (Files.exists(current)) {
                return current;
            }
            current = current.getParent();
        }
        return null;
    }

    private String human(long bytes) {
        if (bytes <= 0) {
            return "0 B";
        }
        double value = bytes;
        String[] units = {"B", "KB", "MB", "GB", "TB", "PB"};
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format("%.2f %s", value, units[unit]);
    }

    /** 缓存条目，过期时间用毫秒时间戳，简单省事 */
    private record Cached(Usage usage, long expireAt) {
    }
}
