package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.enums.SessionType;

/**
 * 当前请求的调用方身份，由 {@link AuthFilter} 写入、{@link AuditInterceptor} 读取。
 *
 * <p>用 ThreadLocal 而不是往 request attribute 里塞，是为了让服务层也能拿到身份
 * （比如后面按主体做配额、限速）。请求结束必须 {@link #clear()}，否则线程复用时串号。</p>
 */
public final class AuthContext {

    /** 请求属性名。异步请求（StreamingResponseBody）会换线程，ThreadLocal 拿不到，必须再存一份 */
    public static final String ATTR = "auth.principal";

    private static final ThreadLocal<Principal> HOLDER = new ThreadLocal<>();

    private AuthContext() {
    }

    /**
     * 调用方身份。
     *
     * @param name        主体名，API Key 的名字或 signed-link / anonymous
     * @param mode        认证方式：KEY / KEY_DB / SESSION / SIGNED / NONE
     * @param admin       是否允许访问管理接口
     * @param sessionType 该主体的会话档位；只有换票时才用得上，其余场景是短会话
     */
    public record Principal(String name, String mode, boolean admin, SessionType sessionType) {

        /** 不关心档位的场景（匿名、签名链接、审计读取）用这个 */
        public Principal(String name, String mode, boolean admin) {
            this(name, mode, admin, SessionType.SHORT);
        }
    }

    public static void set(String name, String mode, boolean admin) {
        HOLDER.set(new Principal(name, mode, admin));
    }

    /** 同时写入 ThreadLocal 与请求属性，供后续异步线程读取 */
    public static void bind(jakarta.servlet.http.HttpServletRequest request, String name, String mode, boolean admin) {
        bind(request, name, mode, admin, SessionType.SHORT);
    }

    /**
     * 带会话档位的绑定。换票要用档位决定票据寿命，所以认证时就得把它带上来。
     *
     * @param request     请求
     * @param name        主体名
     * @param mode        认证方式
     * @param admin       是否管理员
     * @param sessionType 会话档位
     */
    public static void bind(jakarta.servlet.http.HttpServletRequest request, String name, String mode,
                            boolean admin, SessionType sessionType) {
        Principal principal = new Principal(name, mode, admin, sessionType);
        HOLDER.set(principal);
        request.setAttribute(ATTR, principal);
    }

    /** 当前身份，永不为 null，未认证时返回 anonymous */
    public static Principal current() {
        Principal principal = HOLDER.get();
        return principal == null ? new Principal("anonymous", "NONE", false) : principal;
    }

    /** 优先取请求属性，取不到再退回当前线程 */
    public static Principal of(jakarta.servlet.http.HttpServletRequest request) {
        Object attr = request.getAttribute(ATTR);
        return attr instanceof Principal principal ? principal : current();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
