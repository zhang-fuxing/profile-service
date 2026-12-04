package com.zhangfuxing.profileservice.gateway.model;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 一个数据源声明。可写在接口文件顶层的 {@code datasources} 下，也可写在
 * {@code application.yml} 的 {@code gateway.datasources} 下。
 *
 * <p>{@code url} / {@code username} / {@code password} 支持 {@code ${ENV:默认值}} 环境占位符，
 * 但只在启动与热加载时解析一次：请求参数永远不能影响连接串，避免把数据库地址变成请求可控项。</p>
 */
public class DatasourceDefinition {

    /** 数据源名，端点通过 {@code datasource: 名称} 引用，同一份配置内必须唯一。 */
    private String name;

    /** JDBC URL，如 {@code jdbc:sqlite:./db/commons.db}。 */
    private String url;

    /** 驱动类名，如 {@code org.sqlite.JDBC}；不填则交给 DriverManager 按 URL 选择。 */
    private String driverClassName;

    private String username;

    private String password;

    /**
     * HikariCP 池参数，键用 kebab-case（与 YAML 风格一致），如
     * {@code maximum-pool-size}、{@code minimum-idle}、{@code connection-timeout-ms}。
     * 只支持白名单内的键，写错会直接报配置错误，而不是被静默忽略。
     */
    private Map<String, Object> hikari = new LinkedHashMap<>();

    /** 是否把连接标记为只读，默认 true；仅当确实需要写入时才关闭。 */
    private boolean readOnly = true;

    /** 启动时是否做一次连通性检查，默认 false：数据库比服务晚启动时不应拖垮网关。 */
    private boolean connectivityCheckOnStartup;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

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

    public Map<String, Object> getHikari() {
        return hikari;
    }

    public void setHikari(Map<String, Object> hikari) {
        this.hikari = hikari == null ? new LinkedHashMap<>() : hikari;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    public boolean isConnectivityCheckOnStartup() {
        return connectivityCheckOnStartup;
    }

    public void setConnectivityCheckOnStartup(boolean connectivityCheckOnStartup) {
        this.connectivityCheckOnStartup = connectivityCheckOnStartup;
    }

    /**
     * 配置签名：连接池是否复用由它判断，只要 url / 驱动 / 账号 / 池参数有任何变化就重建。
     * 密码参与签名，但签名只用于内存比较，不落日志。
     */
    public String signature() {
        return String.join("\u0001",
                nullToEmpty(url),
                nullToEmpty(driverClassName),
                nullToEmpty(username),
                nullToEmpty(password),
                String.valueOf(readOnly),
                String.valueOf(hikari));
    }

    /** 池参数键名归一：小写、下划线转短横线。 */
    public static String normalizeKey(String key) {
        return key == null ? "" : key.trim().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
