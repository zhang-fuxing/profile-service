package com.zhangfuxing.profileservice.transfermodule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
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
 * <p>{@code true} 时把 {@code com.zhangfuxing.profileservice.filetransfer} 整包纳入扫描，并显式接管 JPA
 * （见 {@link TransferJpaConfiguration}）与 Web 前缀（见 {@link TransferWebConfiguration}）。</p>
 *
 * <p>包名怎么分的：{@code filetransfer} 是迁进来的传输引擎（原独立工程整包，内部结构未改），
 * {@code transfermodule} 是本项目的模块装配层（开关、数据源、JPA、Web 前缀），{@code bridge} 是目录端点的桥。
 * 三者拆开是为了让「哪些代码是引擎、哪些是适配」一眼可分：改引擎逻辑去 {@code filetransfer}，
 * 改开关/装配去 {@code transfermodule}，改目录端点对接去 {@code bridge}。
 * 装配层不叫 {@code transfer}：那个名字和引擎的 {@code filetransfer} 只差一个前缀，
 * 找代码时总要停顿一下；叫 {@code transfermodule} 才和「这是模块的装配边界」对得上。
 * 迁入时曾保留上游包名 {@code com.kingshine.filetransfer} 以便同步上游，上游不再维护后统一到本工程包下。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
@ComponentScan(basePackages = "com.zhangfuxing.profileservice.filetransfer")
@EnableConfigurationProperties(FileStorageProperties.class)
@EnableJpaRepositories(
        basePackages = "com.zhangfuxing.profileservice.filetransfer.repository",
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
