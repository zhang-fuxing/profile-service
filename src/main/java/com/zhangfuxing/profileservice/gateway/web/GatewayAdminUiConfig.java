package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 管理台单页应用的静态资源映射。
 *
 * <p>{@code admin-ui} 构建产物放在 {@code classpath:/static/gateway/spa/}，
 * 但页面是从 {@code {admin-path}/ui/} 打开的，浏览器按相对路径请求
 * {@code {admin-path}/ui/assets/xxx.js}，因此这里把该前缀映射到产物目录。
 * 前缀跟随 {@code gateway.admin-path}，改了管理端点前缀也不用重新打包前端。</p>
 */
@Configuration
public class GatewayAdminUiConfig implements WebMvcConfigurer {

    private final GatewayProperties properties;

    public GatewayAdminUiConfig(GatewayProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String prefix = properties.getAdminPath() + "/ui/assets/";
        registry.addResourceHandler(prefix + "**")
                .addResourceLocations("classpath:/static/gateway/spa/assets/")
                .setCachePeriod(3600);
    }
}
