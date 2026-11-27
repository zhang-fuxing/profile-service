package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 端点级轻量访问控制。所有已配置的规则都通过后才放行：
 * IP 白名单 → Basic Auth → 令牌。
 */
public class AccessDefinition {

    /** 期望的令牌值；为空表示不启用令牌校验。 */
    private String token;

    /** 令牌请求头名，默认 {@code X-Access-Token}。 */
    private String header = "X-Access-Token";

    /** 可选的令牌查询参数名；配置后也接受 {@code ?token=xxx}。 */
    private String query;

    /** 可选的令牌 Cookie 名；配置后也接受对应 Cookie。 */
    private String cookie;

    /** Basic Auth 用户名；与 password 同时配置才生效。 */
    private String basicUsername;

    /** Basic Auth 密码。 */
    private String basicPassword;

    /** IP 白名单，支持精确 IP 与 {@code *} 通配，如 {@code 10.0.*.*}；为空表示不限制。 */
    private List<String> allowIps = new ArrayList<>();

    public boolean isConfigured() {
        return hasToken() || hasBasic() || !allowIps().isEmpty();
    }

    public boolean hasToken() {
        return token != null && !token.isBlank();
    }

    public boolean hasBasic() {
        return basicUsername != null && !basicUsername.isBlank()
                && basicPassword != null && !basicPassword.isBlank();
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getHeader() {
        return header == null || header.isBlank() ? "X-Access-Token" : header.trim();
    }

    public void setHeader(String header) {
        this.header = header;
    }

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public String getCookie() {
        return cookie;
    }

    public void setCookie(String cookie) {
        this.cookie = cookie;
    }

    public String getBasicUsername() {
        return basicUsername;
    }

    public void setBasicUsername(String basicUsername) {
        this.basicUsername = basicUsername;
    }

    public String getBasicPassword() {
        return basicPassword;
    }

    public void setBasicPassword(String basicPassword) {
        this.basicPassword = basicPassword;
    }

    public List<String> allowIps() {
        return allowIps == null ? List.of() : allowIps;
    }

    public List<String> getAllowIps() {
        return allowIps;
    }

    public void setAllowIps(List<String> allowIps) {
        this.allowIps = allowIps == null ? new ArrayList<>() : allowIps;
    }
}
