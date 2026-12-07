package com.zhangfuxing.profileservice.transfermodule;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 文件传输模块的 JPA 参数。
 *
 * <p>只暴露运维真正会改的几项：建表策略、方言、批量大小、时区。其余交给 Hibernate 默认值，
 * 避免把「框架内部开关」变成配置负担。</p>
 */
@ConfigurationProperties(prefix = "transfer.jpa")
public class TransferJpaProperties {

    /**
     * 建表策略：{@code update}（默认，首次启动自动建表）、{@code validate}、{@code none}。
     * 生产环境建议先 {@code update} 跑一次，之后改 {@code validate}，防止运行期改表。
     */
    private String ddlAuto = "update";

    /**
     * Hibernate 方言。留空则由连接元数据自动判定；SQLite 需要显式指定社区方言，
     * 否则 Hibernate 7 会报「无法确定方言」。
     */
    private String dialect = "org.hibernate.community.dialect.SQLiteDialect";

    /** JDBC 批量大小，元数据写入以单条为主，默认 50 足够 */
    private int batchSize = 50;

    /** 时间字段的 JDBC 时区 */
    private String timeZone = "Asia/Shanghai";

    /** 是否打印 SQL，默认关闭 */
    private boolean showSql;

    public String getDdlAuto() {
        return ddlAuto;
    }

    public void setDdlAuto(String ddlAuto) {
        this.ddlAuto = ddlAuto;
    }

    public String getDialect() {
        return dialect;
    }

    public void setDialect(String dialect) {
        this.dialect = dialect;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public String getTimeZone() {
        return timeZone;
    }

    public void setTimeZone(String timeZone) {
        this.timeZone = timeZone;
    }

    public boolean isShowSql() {
        return showSql;
    }

    public void setShowSql(boolean showSql) {
        this.showSql = showSql;
    }
}
