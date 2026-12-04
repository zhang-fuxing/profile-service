package com.zhangfuxing.profileservice.gateway.web;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

/**
 * 管理台页面路由。
 *
 * <p>默认（{@code gateway.admin-ui=spa}）由 {@code admin-ui/} 构建出的单页应用接管，
 * 本控制器只负责发入口页与旧地址跳转；{@code legacy} 时回退到内置 Thymeleaf 页面，
 * 接口数据始终由 {@link GatewayAdminController} 提供。</p>
 *
 * <p>单页应用使用 hash 路由，因此地址形如 {@code /__gateway/ui/#/config}，
 * 服务端不需要 history fallback，刷新也不会 404。</p>
 */
@Controller
@RequestMapping("${gateway.admin-path:/__gateway}")
@ConditionalOnProperty(prefix = "gateway", name = "admin-enabled", matchIfMissing = true)
public class AdminPageController {

    /** 前端产物在 classpath 中的目录。 */
    private static final String SPA_INDEX = "static/gateway/spa/index.html";

    private final GatewayProperties properties;

    private final AdminAuthService authService;

    public AdminPageController(GatewayProperties properties, AdminAuthService authService) {
        this.properties = properties;
        this.authService = authService;
    }

    @GetMapping({"", "/", "/ui"})
    public Object entry(Model model, HttpServletRequest request, HttpServletResponse response) {
        if (!properties.spaAdminUi()) {
            return page(model, request, response, "gateway/pages/endpoints");
        }
        return seeOther("/ui/", request, response);
    }

    /** 单页应用入口；末尾斜杠必须保留，否则页面里的相对资源路径会解析到上一级。 */
    @GetMapping({"/ui/", "/ui/index.html"})
    public Object index(Model model, HttpServletRequest request, HttpServletResponse response) {
        if (!properties.spaAdminUi()) {
            return page(model, request, response, "gateway/pages/endpoints");
        }
        return spaIndex();
    }

    @GetMapping({"/ui/endpoints", "/ui/endpoints/"})
    public Object endpoints(Model model, HttpServletRequest request, HttpServletResponse response) {
        if (!properties.spaAdminUi()) {
            return page(model, request, response, "gateway/pages/endpoints");
        }
        return seeOther("/ui/#/endpoints", request, response);
    }

    @GetMapping({"/ui/requests", "/ui/requests/"})
    public Object requests(Model model, HttpServletRequest request, HttpServletResponse response) {
        if (!properties.spaAdminUi()) {
            return page(model, request, response, "gateway/pages/requests");
        }
        return seeOther("/ui/#/requests", request, response);
    }

    @GetMapping({"/ui/config", "/ui/config/"})
    public Object config(Model model, HttpServletRequest request, HttpServletResponse response) {
        if (!properties.spaAdminUi()) {
            return page(model, request, response, "gateway/pages/config");
        }
        return seeOther("/ui/#/config", request, response);
    }

    /**
     * 302 到 {@code contextPath + adminPath + 相对路径}。
     *
     * <p>直接写 {@code Location} 而不是用 {@code RedirectView}，避免 hash 片段被 URL 编码成 {@code %23}。</p>
     */
    private Object seeOther(String path, HttpServletRequest request, HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_FOUND);
        response.setHeader(HttpHeaders.LOCATION, request.getContextPath() + properties.getAdminPath() + path);
        return null;
    }

    /** 返回构建产物中的 index.html；未构建时给出明确提示而不是 404。 */
    private ResponseEntity<Resource> spaIndex() {
        Resource resource = new ClassPathResource(SPA_INDEX);
        if (!resource.exists()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "管理台前端产物缺失，请执行：cd admin-ui && npm install && npm run build:jar");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .contentType(MediaType.TEXT_HTML)
                .body(resource);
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
