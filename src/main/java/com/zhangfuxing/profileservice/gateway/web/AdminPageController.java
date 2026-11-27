package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 管理台页面路由。页面使用 Thymeleaf 渲染，接口数据仍由 {@link GatewayAdminController} 提供。
 * 配置了 {@code admin-token} 且未登录时统一返回登录页。
 */
@Controller
@RequestMapping("${gateway.admin-path:/__gateway}")
@ConditionalOnProperty(prefix = "gateway", name = "admin-enabled", matchIfMissing = true)
public class AdminPageController {

    private final GatewayProperties properties;

    private final AdminAuthService authService;

    public AdminPageController(GatewayProperties properties, AdminAuthService authService) {
        this.properties = properties;
        this.authService = authService;
    }

    @GetMapping({"", "/", "/ui", "/ui/"})
    public String endpoints(Model model, HttpServletRequest request, HttpServletResponse response) {
        return page(model, request, response, "gateway/pages/endpoints");
    }

    @GetMapping({"/ui/requests", "/ui/requests/"})
    public String requests(Model model, HttpServletRequest request, HttpServletResponse response) {
        return page(model, request, response, "gateway/pages/requests");
    }

    @GetMapping({"/ui/config", "/ui/config/"})
    public String config(Model model, HttpServletRequest request, HttpServletResponse response) {
        return page(model, request, response, "gateway/pages/config");
    }

    private String page(Model model, HttpServletRequest request,
                        HttpServletResponse response, String view) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        String adminPath = properties.getAdminPath();
        model.addAttribute("adminPath", adminPath);
        model.addAttribute("adminBase", request.getContextPath() + adminPath);
        if (authService.required() && !authService.isAuthenticated(request)) {
            return "gateway/login";
        }
        model.addAttribute("endpointsUrl", adminPath + "/ui");
        model.addAttribute("requestsUrl", adminPath + "/ui/requests");
        model.addAttribute("configUrl", adminPath + "/ui/config");
        return view;
    }
}
