package com.zhangfuxing.profileservice.transfermodule;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 文件传输模块的元数据库配置。
 *
 * <p>刻意不复用网关的 {@code gateway.datasources}：后者是业务查询库，只读、按需建池、允许
 * 用户在 YAML 里随便加；这里是 JPA 的元数据库，需要读写、需要建表，混在一起会让
 * {@code ddl-auto} 有机会动到业务库。两边物理隔离，出问题也互不影响。</p>
 *
 * <p>默认落到 SQLite 文件库，适合单机部署；要切 MySQL/PostgreSQL/金仓时只改 url 与
 * driver-class-name，表结构由 Hibernate 自动维护。</p>
 */
@ConfigurationProperties(prefix = "transfer.datasource")
public class TransferDataSourceProperties {

    /** JDBC 地址，默认与传输数据同目录的 SQLite 文件 */
    private String url = "jdbc:sqlite:./data/transfer/meta.db";

    /** 驱动类名；SQLite 用 org.sqlite.JDBC，MySQL 用 com.mysql.cj.jdbc.Driver */
    private String driverClassName = "org.sqlite.JDBC";

    /** 用户名，SQLite 不需要 */
    private String username;

    /** 密码，SQLite 不需要 */
    private String password;

    /** 连接池大小。元数据操作都是短事务，不需要大池 */
    private int maximumPoolSize = 4;

    /** 最小空闲连接数 */
    private int minimumIdle = 1;

    /** 获取连接的超时时间（毫秒） */
    private long connectionTimeoutMs = 10_000L;

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getDriverClassName() {
        return driverClassName;
    }

    public void setDriverClassName(String driverClassName) {
        this.driverClassName = driverClassName;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public int getMaximumPoolSize() {
        return maximumPoolSize;
    }

    public void setMaximumPoolSize(int maximumPoolSize) {
        this.maximumPoolSize = maximumPoolSize;
    }

    public int getMinimumIdle() {
        return minimumIdle;
    }

    public void setMinimumIdle(int minimumIdle) {
        this.minimumIdle = minimumIdle;
    }

    public long getConnectionTimeoutMs() {
        return connectionTimeoutMs;
    }

    public void setConnectionTimeoutMs(long connectionTimeoutMs) {
        this.connectionTimeoutMs = connectionTimeoutMs;
    }
}
