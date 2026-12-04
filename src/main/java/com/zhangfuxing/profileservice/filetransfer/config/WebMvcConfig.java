package com.zhangfuxing.profileservice.filetransfer.config;

import com.zhangfuxing.profileservice.filetransfer.web.AuditInterceptor;
import com.zhangfuxing.profileservice.filetransfer.web.ConsoleGuardInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuditInterceptor auditInterceptor;

    private final ConsoleGuardInterceptor consoleGuard;

    /** 模块挂载前缀，默认 /transfer；独立部署时配成空串 */
    private final String prefix;

    public WebMvcConfig(AuditInterceptor auditInterceptor,
                        ConsoleGuardInterceptor consoleGuard,
                        @Value("${transfer.web.prefix:/transfer}") String prefix) {
        this.auditInterceptor = auditInterceptor;
        this.consoleGuard = consoleGuard;
        this.prefix = normalize(prefix);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(auditInterceptor).addPathPatterns(prefix + "/api/**");
        // 控制台入口：页面、它的静态资源、标签页图标。
        // 必须始终注册：产物打进 jar 后，即使 console.enabled=false，静态资源处理器照样能取到文件，
        // 只有这个拦截器能把它们挡成 404。本类只在 transfer 模块开启时装配，
        // 路径又限定在 /transfer 下，所以不会误拦主应用的 /、/index.html、/assets/**。
        registry.addInterceptor(consoleGuard)
                .addPathPatterns(prefix, prefix + "/", prefix + "/*.html",
                        prefix + "/favicon.ico", prefix + "/favicon.svg", prefix + "/assets/**");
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
