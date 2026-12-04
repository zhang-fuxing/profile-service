package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.config.EndpointConfigLoader;
import com.zhangfuxing.profileservice.gateway.config.EndpointConfigLoader.LoadResult;
import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.support.ConfigValidator;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 路由注册表：持有当前生效的路由快照，并负责加载/校验/热更新。
 *
 * <p>快照整体替换（Copy-on-write），请求线程读到的永远是一个完整一致的快照，
 * 热更新过程中不会出现「一半旧路由一半新路由」的状态。</p>
 */
@Component
public class GatewayRegistry {

    private static final Logger log = LoggerFactory.getLogger(GatewayRegistry.class);

    private final EndpointConfigLoader loader;

    private final ConfigValidator validator;

    private final GatewayProperties properties;

    private final com.zhangfuxing.profileservice.gateway.db.DatasourceRegistry datasourceRegistry;

    private final AtomicReference<Snapshot> snapshotRef = new AtomicReference<>(Snapshot.empty());

    private final Instant startedAt = Instant.now();

    private ScheduledExecutorService watcher;

    public GatewayRegistry(EndpointConfigLoader loader,
                           ConfigValidator validator,
                           GatewayProperties properties,
                           com.zhangfuxing.profileservice.gateway.db.DatasourceRegistry datasourceRegistry) {
        this.loader = loader;
        this.validator = validator;
        this.properties = properties;
        this.datasourceRegistry = datasourceRegistry;
    }

    @PostConstruct
    public void init() {
        reload();
        int interval = properties.getReloadIntervalSeconds();
        if (interval > 0) {
            watcher = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "gateway-config-watcher");
                thread.setDaemon(true);
                return thread;
            });
            watcher.scheduleWithFixedDelay(this::reloadIfChanged, interval, interval, TimeUnit.SECONDS);
            log.info("gateway config watcher started, interval={}s", interval);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (watcher != null) {
            watcher.shutdownNow();
        }
    }

    /**
     * 重新加载并原子替换路由快照。校验失败且 fail-fast=true 时抛出异常，旧快照保持不变。
     */
    public synchronized Snapshot reload() {
        long startNanos = System.nanoTime();

        LoadResult result = loader.load();
        for (String warning : result.warnings()) {
            log.warn("gateway config warning: {}", warning);
        }

        List<String> errors = validator.validate(result.endpoints(), result.datasources());
        if (!errors.isEmpty()) {
            String detail = String.join("\n - ", errors);
            if (properties.isFailFast()) {
                throw new IllegalStateException("gateway 配置校验失败（" + errors.size() + " 项）:\n - " + detail);
            }
            errors.forEach(error -> log.error("gateway config error: {}", error));
        }

        // 校验通过后再建连接池：坏配置不应该留下半开的池。
        datasourceRegistry.reconcile(result.datasources());

        List<Route> routes = new ArrayList<>();
        for (EndpointDefinition endpoint : result.endpoints()) {
            if (endpoint.isEnabled()) {
                routes.add(new Route(endpoint));
            }
        }
        routes.sort(Route.SPECIFICITY_ORDER);

        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;
        Snapshot snapshot = new Snapshot(
                List.copyOf(routes),
                List.copyOf(result.endpoints()),
                Instant.now(),
                elapsedMillis,
                List.copyOf(result.sources()),
                List.copyOf(result.warnings()),
                result.fingerprint(),
                Map.copyOf(result.endpointSources()),
                List.copyOf(result.datasources()));
        snapshotRef.set(snapshot);

        if (routes.isEmpty()) {
            log.warn("gateway 未加载到任何接口，请检查 gateway.endpoint-files 配置");
        } else {
            log.info("gateway routes loaded: endpoints={}, routes={}, cost={}ms, sources={}",
                    snapshot.endpoints().size(), routes.size(), elapsedMillis, snapshot.sources());
        }
        return snapshot;
    }

    public List<Route> routes() {
        return snapshotRef.get().routes();
    }

    public Snapshot snapshot() {
        return snapshotRef.get();
    }

    public Instant startedAt() {
        return startedAt;
    }

    private void reloadIfChanged() {
        try {
            String current = loader.currentFingerprint();
            if (current.equals(snapshotRef.get().fingerprint())) {
                return;
            }
            log.info("gateway 检测到配置文件变化，开始热加载");
            reload();
        } catch (Exception ex) {
            log.warn("gateway 热加载失败，继续使用旧配置: {}", ex.getMessage());
        }
    }

    /**
     * 路由快照。
     */
    public record Snapshot(List<Route> routes,
                           List<EndpointDefinition> endpoints,
                           Instant loadedAt,
                           long loadMillis,
                           List<String> sources,
                           List<String> warnings,
                           String fingerprint,
                           Map<String, String> endpointSources,
                           List<com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition> datasources) {

        public static Snapshot empty() {
            return new Snapshot(List.of(), List.of(), null, 0, List.of(), List.of(), "", Map.of(), List.of());
        }
    }
}
