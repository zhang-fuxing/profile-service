package com.zhangfuxing.profileservice.gateway.model;

/**
 * 目录共享的访问凭据：配置后整个共享目录（浏览、下载、ZIP、上传、新建目录）都需要先登录。
 *
 * <p>未配置 {@code username}/{@code password} 时目录保持公开访问。密码只以明文写在配置里，
 * 但浏览器提交时会先用服务端下发的 RSA 公钥加密，服务端解密后再比对，避免明文密码出现在网络与访问日志中。</p>
 */
public class DirectoryAuthDefinition {

    /** 访问用户名。 */
    private String username;

    /** 访问密码（明文保存，浏览器端用 RSA 加密后提交）。 */
    private String password;

    /** 登录会话有效期（分钟），默认 120。 */
    private long sessionTtlMinutes = 120;

    /** 用户名与密码都配置了才算启用认证。 */
    public boolean isConfigured() {
        return username != null && !username.isBlank()
                && password != null && !password.isBlank();
    }

    /** 只配置了其中一项，属于无效配置。 */
    public boolean isPartiallyConfigured() {
        boolean hasUsername = username != null && !username.isBlank();
        boolean hasPassword = password != null && !password.isBlank();
        return hasUsername != hasPassword;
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

    public long getSessionTtlMinutes() {
        return sessionTtlMinutes;
    }

    public void setSessionTtlMinutes(long sessionTtlMinutes) {
        this.sessionTtlMinutes = sessionTtlMinutes;
    }
}
