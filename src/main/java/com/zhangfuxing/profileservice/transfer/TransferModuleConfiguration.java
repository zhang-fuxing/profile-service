package com.zhangfuxing.profileservice.transfer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kingshine.filetransfer.config.FileStorageProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 文件传输模块的总开关。
 *
 * <p>{@code modules.transfer.enabled=false}（默认）时，这个配置类整体不生效：
 * transfer 的 Controller、Service、Filter、JPA 仓储都不会进入容器，也不会创建元数据库。
 * 主应用保持「纯配置驱动端点服务」的原有行为。</p>
 *
 * <p>{@code true} 时把 {@code com.kingshine.filetransfer} 整包纳入扫描，并显式接管 JPA
 * （见 {@link TransferJpaConfiguration}）与 Web 前缀（见 {@link TransferWebConfiguration}）。</p>
 *
 * <p>为什么保留原包名：这部分代码来自独立的 file-transfer 工程，保留包名后上游更新可以整包
 * 覆盖，冲突面最小；包名本身也清楚标示了「这是内嵌模块，不是网关自己的代码」。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
@ComponentScan(basePackages = "com.kingshine.filetransfer")
@EnableConfigurationProperties(FileStorageProperties.class)
@EnableJpaRepositories(
        basePackages = "com.kingshine.filetransfer.repository",
        entityManagerFactoryRef = "transferEntityManagerFactory",
        transactionManagerRef = "transferTransactionManager")
@EnableScheduling
@Import({TransferJpaConfiguration.class, TransferWebConfiguration.class})
public class TransferModuleConfiguration {

    /**
     * 传输模块自用的 Jackson 2 序列化器。
     *
     * <p>Spring Boot 4 的 MVC 已切到 Jackson 3（{@code tools.jackson}），不再提供
     * {@code com.fasterxml.jackson.databind.ObjectMapper} 这个 Bean。transfer 里
     * {@code AuthFilter} 和 {@code ConsoleGuardInterceptor} 直接按类型注入它，没有这个 Bean
     * 会在启动时报「找不到 ObjectMapper」。</p>
     *
     * <p>它只用于两处「过滤器/拦截器里手写 JSON 错误响应」，不参与 MVC 的消息转换，
     * 因此与 Jackson 3 共存没有行为冲突。</p>
     */
    @Bean
    public ObjectMapper transferObjectMapper() {
        return new ObjectMapper();
    }
}
