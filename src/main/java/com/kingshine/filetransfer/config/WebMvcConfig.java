package com.kingshine.filetransfer.config;

import com.kingshine.filetransfer.web.AuditInterceptor;
import com.kingshine.filetransfer.web.ConsoleGuardInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web 层装配：注册审计拦截器与控制台开关。
 *
 * <p>融合进 profile-service 后，本模块挂在 {@code /transfer} 前缀下，拦截器的匹配路径
 * 必须跟着加前缀，否则 {@code /api/**} 匹配不到实际映射 {@code /transfer/api/**}，
 * 表现是「接口能用，但审计一条不写」。</p>
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuditInterceptor auditInterceptor;

    private final ConsoleGuardInterceptor consoleGuard;

    private final boolean consoleEnabled;

    /** 模块挂载前缀，默认 /transfer；独立部署时配成空串 */
    private final String prefix;

    public WebMvcConfig(AuditInterceptor auditInterceptor,
                        ConsoleGuardInterceptor consoleGuard,
                        FileStorageProperties properties,
                        @Value("${transfer.web.prefix:/transfer}") String prefix) {
        this.auditInterceptor = auditInterceptor;
        this.consoleGuard = consoleGuard;
        this.consoleEnabled = properties.getConsole().isEnabled();
        this.prefix = normalize(prefix);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(auditInterceptor).addPathPatterns(prefix + "/api/**");
        // 控制台入口：页面、它的静态资源、标签页图标。开关关掉时这几类一律 404。
        // 关闭时干脆不注册：这几个路径在融合后属于主应用，注册了会误拦网关的页面。
        if (consoleEnabled) {
            registry.addInterceptor(consoleGuard)
                    .addPathPatterns(prefix, prefix + "/index.html", prefix + "/favicon.ico",
                            prefix + "/favicon.svg", prefix + "/assets/**");
        }
    }

    /** 前缀归一化：以 / 开头、不以 / 结尾；空串表示挂在根路径 */
    private static String normalize(String value) {
        if (value == null || value.isBlank() || "/".equals(value.trim())) {
            return "";
        }
        String result = value.trim();
        if (!result.startsWith("/")) {
            result = "/" + result;
        }
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
