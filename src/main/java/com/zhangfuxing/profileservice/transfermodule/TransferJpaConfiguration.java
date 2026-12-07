package com.zhangfuxing.profileservice.transfermodule;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/**
 * 文件传输模块的 JPA 装配。
 *
 * <p>主应用没有 JPA，引入 {@code spring-boot-starter-data-jpa} 后 Boot 的自动配置会尝试
 * 自己建 {@code DataSource} 与 {@code EntityManagerFactory}。这里全部显式接管：
 * 独立的 {@code transferDataSource}、独立的 EMF 与事务管理器，并在主配置里排除
 * {@code DataSourceAutoConfiguration} 与 {@code HibernateJpaAutoConfiguration}。</p>
 *
 * <p>为什么不复用网关的 Hikari 池：网关的池是「按端点配置懒建、只读查询」，生命周期跟着端点
 * 配置走；JPA 需要的是启动即建、可读写、带事务的元数据库。两者的池参数、故障语义都不同。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
@EnableConfigurationProperties({TransferDataSourceProperties.class, TransferJpaProperties.class})
public class TransferJpaConfiguration {

    /** 元数据实体所在包，与仓储接口的扫描范围分开声明，避免误扫网关的模型类 */
    private static final String ENTITY_PACKAGE = "com.zhangfuxing.profileservice.filetransfer.entity";

    /**
     * 元数据库连接池。
     *
     * <p>建池前先确保 SQLite/H2 的库文件目录存在；连接池本身用 Hikari，
     * 与网关一致，运维只需要认识一种池。</p>
     */
    @Bean(destroyMethod = "close")
    public HikariDataSource transferDataSource(TransferDataSourceProperties properties) {
        TransferPaths.ensureDatabaseDirectory(properties.getUrl());

        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName("transfer-meta");
        dataSource.setJdbcUrl(properties.getUrl());
        if (StringUtils.hasText(properties.getDriverClassName())) {
            dataSource.setDriverClassName(properties.getDriverClassName());
        }
        if (StringUtils.hasText(properties.getUsername())) {
            dataSource.setUsername(properties.getUsername());
        }
        if (StringUtils.hasText(properties.getPassword())) {
            dataSource.setPassword(properties.getPassword());
        }
        dataSource.setMaximumPoolSize(properties.getMaximumPoolSize());
        dataSource.setMinimumIdle(properties.getMinimumIdle());
        dataSource.setConnectionTimeout(properties.getConnectionTimeoutMs());
        if (isSqlite(properties.getUrl())) {
            // SQLite 同一时刻只允许一个写者。上传/续传与统计任务会短暂抢写锁，
            // 驱动默认立刻抛 SQLITE_BUSY；这里改成等一会儿，把瞬时冲突变成排队。
            dataSource.setConnectionInitSql("PRAGMA busy_timeout=5000");
        }
        return dataSource;
    }

    /** 是否为 SQLite 连接串（内置默认库，也是唯一需要单独调写锁行为的库） */
    private static boolean isSqlite(String url) {
        return url != null && url.startsWith("jdbc:sqlite:");
    }

    /**
     * 元数据实体管理器。
     *
     * <p>方言默认显式指定 SQLite 社区方言——Hibernate 7 不会从 SQLite 的连接元数据里
     * 自动推断出方言，留空会在启动时报「无法确定方言」。</p>
     */
    @Bean
    public LocalContainerEntityManagerFactoryBean transferEntityManagerFactory(
            @Qualifier("transferDataSource") DataSource dataSource,
            TransferJpaProperties jpa) {
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setPackagesToScan(ENTITY_PACKAGE);
        factory.setPersistenceUnitName("transfer");

        HibernateJpaVendorAdapter adapter = new HibernateJpaVendorAdapter();
        adapter.setShowSql(jpa.isShowSql());
        factory.setJpaVendorAdapter(adapter);

        Map<String, Object> properties = new HashMap<>();
        properties.put("hibernate.hbm2ddl.auto", jpa.getDdlAuto());
        properties.put("hibernate.jdbc.batch_size", jpa.getBatchSize());
        properties.put("hibernate.jdbc.time_zone", jpa.getTimeZone());
        if (StringUtils.hasText(jpa.getDialect())) {
            properties.put("hibernate.dialect", jpa.getDialect());
        }
        factory.setJpaPropertyMap(properties);
        return factory;
    }

    /** 元数据库的事务管理器，transfer 的 {@code @Transactional} 默认走它 */
    @Bean
    public PlatformTransactionManager transferTransactionManager(
            @Qualifier("transferEntityManagerFactory") EntityManagerFactory entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory);
    }
}
