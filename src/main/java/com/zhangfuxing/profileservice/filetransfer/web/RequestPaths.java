package com.zhangfuxing.profileservice.filetransfer.web;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 请求路径的唯一入口：永远返回「应用内路径」，不带部署前缀。
 *
 * <p>同一个请求经过 {@code server.servlet.context-path=/fts} 之后，
 * {@code getRequestURI()} 是 {@code /fts/api/v1/files/xxx}，而代码里所有路径判断
 * （鉴权白名单、审计动作识别、fileId 提取、签名下载匹配）写的都是 {@code /api/v1/files/xxx}。
 * 少剥一层前缀，表现是「一加前缀，白名单失效、所有接口都要凭据，审计动作全变成 OTHER」，
 * 而且这类错误在单机开发时完全不可见——部署到带前缀的环境才炸。</p>
 *
 * <p>剥前缀只有这一个实现，和 {@link ClientIpResolver} 是同一个思路：
 * 这类「全局约定」散落成多处 {@code substring}，改一次就得靠搜索保证不漏。
 * 以后要支持「网关去掉前缀再转发」之类的部署形态，也只需要改这里。</p>
 *
 * <p>融合进 profile-service 后，本模块不再独占根路径，而是挂在 {@code /transfer} 下。
 * 这个前缀由 {@code TransferWebConfiguration} 在启动时写入，语义与 context-path 相同：
 * 先剥 context-path，再剥模块前缀，业务代码看到的永远是 {@code /api/v1/...}。</p>
 */
public final class RequestPaths {

    /** 模块挂载前缀，空串表示挂在根路径（独立部署时的行为） */
    private static volatile String appPrefix = "";

    private RequestPaths() {
    }

    /**
     * 设置模块挂载前缀，由装配类在启动时调用一次。
     *
     * @param prefix 形如 {@code /transfer}；空串或 null 表示不剥
     */
    public static void setAppPrefix(String prefix) {
        if (prefix == null || prefix.isBlank() || "/".equals(prefix)) {
            appPrefix = "";
            return;
        }
        String value = prefix.trim();
        if (!value.startsWith("/")) {
            value = "/" + value;
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        appPrefix = value;
    }

    /** 当前模块挂载前缀，独立部署时为空串 */
    public static String appPrefix() {
        return appPrefix;
    }

    /**
     * 取应用内路径。
     *
     * @param request 当前请求
     * @return 形如 {@code /api/v1/files/xxx}；根路径返回 {@code /}，不会返回 null 或空串
     */
    public static String withinApp(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || uri.isEmpty()) {
            return "/";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        String prefix = appPrefix;
        if (!prefix.isEmpty() && uri.startsWith(prefix)) {
            uri = uri.substring(prefix.length());
            // /transfer 本身也要还原成根路径，否则会返回空串
            if (uri.isEmpty()) {
                uri = "/";
            }
        }
        return uri;
    }

    /**
     * Cookie 的作用路径：应用被挂在子路径下时收窄到该子路径，避免同域其它应用收到这张票据。
     *
     * @param request 当前请求
     * @return {@code /fts}、{@code /transfer} 或 {@code /}（不挂前缀时）
     */
    public static String cookiePath(HttpServletRequest request) {
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty()) {
            return contextPath;
        }
        return appPrefix.isEmpty() ? "/" : appPrefix;
    }
}
