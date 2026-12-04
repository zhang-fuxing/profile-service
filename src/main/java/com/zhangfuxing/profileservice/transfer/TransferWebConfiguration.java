package com.zhangfuxing.profileservice.transfer;

import com.kingshine.filetransfer.web.AuthFilter;
import com.kingshine.filetransfer.web.RequestPaths;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 文件传输模块的 Web 装配：给它一个独立的 URL 前缀，并把鉴权过滤器限制在这个前缀下。
 *
 * <p>前缀不是可选的装饰，而是两个模块共存的前提：transfer 的所有接口都写在 {@code /api/v1/**}
 * 下，网关的端点也常配成 {@code /api/v1/...}，不加前缀必然撞路由。</p>
 *
 * <p>用 {@link PathMatchConfigurer#addPathPrefix} 统一加前缀，而不是逐个改 Controller 的
 * {@code @RequestMapping}：前者是一处配置，后者要改六个控制器且容易漏；上游同步时也不会冲突。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
public class TransferWebConfiguration implements WebMvcConfigurer {

    /** 传输模块统一前缀，默认 /transfer，可用 transfer.web.prefix 覆盖 */
    private final String prefix;

    public TransferWebConfiguration(@Value("${transfer.web.prefix:/transfer}") String prefix) {
        this.prefix = normalize(prefix);
    }

    /**
     * 把前缀写进 {@link RequestPaths}，让鉴权白名单、审计动作识别、下载签名匹配
     * 都能拿到「剥掉前缀后的应用内路径」。
     */
    @PostConstruct
    void registerPrefix() {
        RequestPaths.setAppPrefix(prefix);
    }

    /** 只给 transfer 的控制器加前缀，网关的映射不受影响 */
    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        configurer.addPathPrefix(prefix, type -> type.getPackageName().startsWith("com.kingshine.filetransfer.web"));
    }

    /**
     * 鉴权过滤器只作用于 {@code /transfer/*}。
     *
     * <p>这里必须显式注册 {@link FilterRegistrationBean}：{@link AuthFilter} 上有 {@code @Component}，
     * 不覆盖的话 Boot 会把它注册到 {@code /*}，结果是网关的所有端点都被要求带 API Key。</p>
     */
    @Bean
    public FilterRegistrationBean<AuthFilter> transferAuthFilterRegistration(AuthFilter authFilter) {
        FilterRegistrationBean<AuthFilter> registration = new FilterRegistrationBean<>(authFilter);
        registration.setName("transferAuthFilter");
        registration.addUrlPatterns(prefix + "/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setAsyncSupported(true);
        return registration;
    }

    /** 统一前缀格式：必须以 / 开头、不以 / 结尾 */
    private static String normalize(String value) {
        String result = value == null ? "" : value.trim();
        if (result.isEmpty()) {
            return "";
        }
        if (!result.startsWith("/")) {
            result = "/" + result;
        }
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
