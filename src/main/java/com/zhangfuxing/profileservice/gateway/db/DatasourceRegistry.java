package com.zhangfuxing.profileservice.gateway.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 数据源注册表：按名称维护 {@link HikariDataSource}，负责热加载时的复用与重建。
 *
 * <p>关键取舍：</p>
 * <ul>
 *     <li>热加载只重建「配置签名变了」的数据源，其余连接池原样复用，避免每次 reload 把连接全断掉；</li>
 *     <li>建池不校验连通性（{@code initialization-fail-timeout=-1}），数据库比服务晚启动时网关仍能起来，
 *     真正的连接错误在第一次查询时以 502 返回；</li>
 *     <li>驱动类缺失、池参数写错属于配置错误，直接抛异常让 reload 失败，不带着坏配置运行。</li>
 * </ul>
 */
@Component
public class DatasourceRegistry {

    private static final Logger log = LoggerFactory.getLogger(DatasourceRegistry.class);

    /** 默认池参数：面向联调场景，够用且不会在数据库不可用时长时间阻塞。 */
    private static final int DEFAULT_MAX_POOL_SIZE = 4;
    private static final long DEFAULT_CONNECTION_TIMEOUT_MS = 3000L;

    /** 已建好的数据源：name → 条目（签名 + 池）。 */
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    /**
     * 用最新配置对齐连接池：新增的建池、签名变化的重建、配置里删掉或类型不匹配的关闭。
     *
     * @param definitions 合并后的数据源声明
     */
    public synchronized void reconcile(List<DatasourceDefinition> definitions) {
        Map<String, DatasourceDefinition> incoming = new LinkedHashMap<>();
        for (DatasourceDefinition definition : definitions == null ? List.<DatasourceDefinition>of() : definitions) {
            if (definition == null || definition.getName() == null || definition.getName().isBlank()) {
                continue;
            }
            String name = definition.getName().trim();
            DatasourceDefinition previous = incoming.putIfAbsent(name, definition);
            if (previous != null) {
                throw new IllegalStateException("数据源重名: " + name + "，同一份配置里名称必须唯一");
            }
        }

        // 先关掉已经不存在的数据源，再重建变化的，最后新增加载的。
        for (String name : new ArrayList<>(entries.keySet())) {
            if (!incoming.containsKey(name)) {
                closeQuietly(entries.remove(name), name);
            }
        }
        for (Map.Entry<String, DatasourceDefinition> item : incoming.entrySet()) {
            String name = item.getKey();
            DatasourceDefinition definition = item.getValue();
            String signature = definition.signature();
            Entry existing = entries.get(name);
            if (existing != null && existing.signature().equals(signature)) {
                continue;
            }
            if (existing != null) {
                closeQuietly(existing, name);
            }
            entries.put(name, new Entry(signature, create(name, definition), definition.isReadOnly()));
        }
    }

    /**
     * 取数据源；未声明时抛出可读错误，而不是让调用方拿到 null 再 NPE。
     */
    public DataSource require(String name) {
        Entry entry = name == null ? null : entries.get(name.trim());
        if (entry == null) {
            throw new DataSourceNotFoundException(name);
        }
        return entry.dataSource();
    }

    /** 数据源是否存在（校验阶段用，不建连接）。 */
    public boolean contains(String name) {
        return name != null && entries.containsKey(name.trim());
    }

    /** 该数据源是否声明为只读（执行期按连接设置）。 */
    public boolean isReadOnly(String name) {
        Entry entry = name == null ? null : entries.get(name.trim());
        return entry != null && entry.readOnly();
    }

    /** 管理端展示用的池状态快照；不包含密码。 */
    public List<Status> status() {
        List<Status> list = new ArrayList<>();
        entries.forEach((name, entry) -> {
            HikariDataSource pool = entry.dataSource();
            list.add(new Status(name,
                    entry.readOnly(),
                    pool.getJdbcUrl(),
                    pool.getDriverClassName(),
                    pool.getHikariPoolMXBean() == null ? 0 : pool.getHikariPoolMXBean().getActiveConnections(),
                    pool.getHikariPoolMXBean() == null ? 0 : pool.getHikariPoolMXBean().getIdleConnections(),
                    pool.getHikariPoolMXBean() == null ? 0 : pool.getHikariPoolMXBean().getTotalConnections(),
                    pool.isRunning()));
        });
        list.sort((left, right) -> left.name().compareTo(right.name()));
        return list;
    }

    @PreDestroy
    public synchronized void shutdown() {
        for (String name : new ArrayList<>(entries.keySet())) {
            closeQuietly(entries.remove(name), name);
        }
    }

    /**
     * 按配置创建连接池。池参数只接受白名单键，写错直接失败，避免「配了但没生效」。
     */
    private HikariDataSource create(String name, DatasourceDefinition definition) {
        if (definition.getUrl() == null || definition.getUrl().isBlank()) {
            throw new IllegalStateException("数据源 " + name + " 缺少 url");
        }
        HikariConfig config = new HikariConfig();
        config.setPoolName("gw-" + name);
        config.setJdbcUrl(definition.getUrl().trim());
        if (definition.getDriverClassName() != null && !definition.getDriverClassName().isBlank()) {
            config.setDriverClassName(definition.getDriverClassName().trim());
        }
        if (definition.getUsername() != null) {
            config.setUsername(definition.getUsername());
        }
        if (definition.getPassword() != null) {
            config.setPassword(definition.getPassword());
        }
        // 注意：不把 readOnly 交给 Hikari 的池级配置。SQLite 驱动不支持 setReadOnly，
        // Hikari 会因此判定连接无效并一直重试到超时。只读语义放在执行期按连接设置（驱动不支持时忽略），
        // 主防线仍是 SQL 静态校验（只允许单条 select/with）。
        config.setReadOnly(false);
        config.setMaximumPoolSize(DEFAULT_MAX_POOL_SIZE);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(DEFAULT_CONNECTION_TIMEOUT_MS);
        // 负数表示启动时不尝试建初始连接：数据库没起也能启动网关。
        config.setInitializationFailTimeout(-1L);
        applyHikariOptions(name, config, definition.getHikari());

        HikariDataSource dataSource = new HikariDataSource(config);
        log.info("datasource created: name={}, url={}, readOnly={}", name,
                maskUrl(config.getJdbcUrl()), definition.isReadOnly());
        if (definition.isConnectivityCheckOnStartup()) {
            checkConnectivity(name, dataSource);
        }
        return dataSource;
    }

    /** 可选的启动连通性检查：失败只告警，不影响启动（除非使用方希望快速发现配置错误）。 */
    private void checkConnectivity(String name, HikariDataSource dataSource) {
        try (java.sql.Connection connection = dataSource.getConnection()) {
            if (!connection.isValid(2)) {
                log.warn("datasource {} 启动连通性检查未通过", name);
            }
        } catch (Exception ex) {
            log.warn("datasource {} 启动连通性检查失败: {}", name, ex.getMessage());
        }
    }

    /**
     * 池参数白名单映射：配置用 kebab-case，Hikari 用驼峰 setter。
     */
    private void applyHikariOptions(String name, HikariConfig config, Map<String, Object> options) {
        if (options == null || options.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Object> option : options.entrySet()) {
            String key = DatasourceDefinition.normalizeKey(option.getKey());
            Object value = option.getValue();
            switch (key) {
                case "maximum-pool-size" -> config.setMaximumPoolSize(asInt(name, key, value));
                case "minimum-idle" -> config.setMinimumIdle(asInt(name, key, value));
                case "connection-timeout-ms" -> config.setConnectionTimeout(asLong(name, key, value));
                case "idle-timeout-ms" -> config.setIdleTimeout(asLong(name, key, value));
                case "max-lifetime-ms" -> config.setMaxLifetime(asLong(name, key, value));
                case "keepalive-time-ms" -> config.setKeepaliveTime(asLong(name, key, value));
                case "validation-timeout-ms" -> config.setValidationTimeout(asLong(name, key, value));
                case "leak-detection-threshold-ms" -> config.setLeakDetectionThreshold(asLong(name, key, value));
                case "initialization-fail-timeout-ms" -> config.setInitializationFailTimeout(asLong(name, key, value));
                case "pool-name" -> config.setPoolName(asText(name, key, value));
                case "connection-test-query" -> config.setConnectionTestQuery(asText(name, key, value));
                case "auto-commit" -> config.setAutoCommit(asBool(name, key, value));
                default -> throw new IllegalStateException(
                        "数据源 " + name + " 不支持池参数 hikari." + option.getKey()
                                + "，可用：maximum-pool-size / minimum-idle / connection-timeout-ms / "
                                + "idle-timeout-ms / max-lifetime-ms / keepalive-time-ms / validation-timeout-ms / "
                                + "leak-detection-threshold-ms / initialization-fail-timeout-ms / pool-name / "
                                + "connection-test-query / auto-commit");
            }
        }
    }

    private int asInt(String name, String key, Object value) {
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("数据源 " + name + " 的 hikari." + key + " 必须是整数");
        }
    }

    private long asLong(String name, String key, Object value) {
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("数据源 " + name + " 的 hikari." + key + " 必须是整数");
        }
    }

    private boolean asBool(String name, String key, Object value) {
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(text)) {
            return true;
        }
        if ("false".equals(text)) {
            return false;
        }
        throw new IllegalStateException("数据源 " + name + " 的 hikari." + key + " 必须是 true/false");
    }

    private String asText(String name, String key, Object value) {
        if (value == null) {
            throw new IllegalStateException("数据源 " + name + " 的 hikari." + key + " 不能为空");
        }
        return String.valueOf(value).trim();
    }

    /** 日志里隐藏连接串中的密码段（{@code user:pass@host} 形式）。 */
    private String maskUrl(String url) {
        if (url == null) {
            return null;
        }
        return url.replaceAll("//([^:/@]+):([^@]*)@", "//$1:***@");
    }

    private void closeQuietly(Entry entry, String name) {
        if (entry == null) {
            return;
        }
        try {
            entry.dataSource().close();
            log.info("datasource closed: {}", name);
        } catch (Exception ex) {
            log.warn("关闭数据源 {} 失败: {}", name, ex.getMessage());
        }
    }

    /** 一个数据源条目：签名用于判断是否需要重建。 */
    private record Entry(String signature, HikariDataSource dataSource, boolean readOnly) {
    }

    /**
     * 管理端展示用的数据源状态。
     */
    public record Status(String name,
                         boolean readOnly,
                         String url,
                         String driverClassName,
                         int activeConnections,
                         int idleConnections,
                         int totalConnections,
                         boolean running) {
    }

    /** 引用了未声明的数据源。 */
    public static class DataSourceNotFoundException extends RuntimeException {

        public DataSourceNotFoundException(String name) {
            super("数据源未声明: " + name + "，请在 datasources 中配置后再引用");
        }
    }
}
