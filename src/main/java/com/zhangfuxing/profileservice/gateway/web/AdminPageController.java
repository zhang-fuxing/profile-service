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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 管理台页面路由。
 *
 * <p>页面由 {@code admin-ui/} 构建出的单页应用提供，本控制器只负责发送入口页与旧地址跳转，
 * 接口数据由 {@link GatewayAdminController} 提供，令牌入口与鉴权交互在前端完成。</p>
 *
 * <p>单页应用使用 hash 路由，因此地址形如 {@code /__gateway/ui/#/config}，
 * 服务端不需要 history fallback，刷新也不会 404。</p>
 */
@Controller
@RequestMapping("${gateway.admin-path:/__gateway}")
@ConditionalOnProperty(prefix = "gateway", name = "admin-enabled", matchIfMissing = true)
public class AdminPageController {

    /** 前端产物在 classpath 中的入口页。 */
    private static final String SPA_INDEX = "static/gateway/spa/index.html";

    private final GatewayProperties properties;

    public AdminPageController(GatewayProperties properties) {
        this.properties = properties;
    }

    @GetMapping({"", "/", "/ui"})
    public Object entry(HttpServletRequest request, HttpServletResponse response) {
        return seeOther("/ui/", request, response);
    }

    /**
     * 单页应用入口。
     *
     * <p>末尾斜杠必须保留，否则页面里的相对资源路径会解析到上一级；
     * 同时把真实管理端点前缀注入到 index.html，前端据此拼接口地址，
     * 这样 {@code admin-path} 改成任意值（含空串、带 context-path）都不会请求错地址。</p>
     */
    @GetMapping({"/ui/", "/ui/index.html"})
    public ResponseEntity<String> index(HttpServletRequest request) {
        Resource resource = new ClassPathResource(SPA_INDEX);
        String html;
        try (InputStream input = resource.getInputStream()) {
            html = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "管理台前端产物缺失，请执行：cd admin-ui && npm install && npm run build:jar", ex);
        }
        String apiBase = request.getContextPath() + properties.getAdminPath();
        String script = "<script>window.__GATEWAY_ADMIN__={apiBase:\"" + apiBase + "\"};</script>";
        String injected = html.contains("</head>")
                ? html.replaceFirst("</head>", script + "</head>")
                : script + html;
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .body(injected);
    }

    @GetMapping({"/ui/endpoints", "/ui/endpoints/"})
    public Object endpoints(HttpServletRequest request, HttpServletResponse response) {
        return seeOther("/ui/#/endpoints", request, response);
    }

    @GetMapping({"/ui/requests", "/ui/requests/"})
    public Object requests(HttpServletRequest request, HttpServletResponse response) {
        return seeOther("/ui/#/requests", request, response);
    }

    @GetMapping({"/ui/config", "/ui/config/"})
    public Object config(HttpServletRequest request, HttpServletResponse response) {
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
}
