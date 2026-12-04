package com.zhangfuxing.profileservice.filetransfer.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

/**
 * Web 控制台的开关闸门。
 *
 * <p>{@code file.storage.console.enabled=false} 时，页面与它的静态资源一律返回
 * {@code 404 + 40410}，实例只保留 {@code /api/**} 与 {@code /actuator/**}。</p>
 *
 * <p>为什么用拦截器而不是给页面入口加个 if：控制台是一个构建出来的静态站点，
 * {@code /}、{@code /index.html} 与 {@code /assets/**} 都由 Spring Boot 的静态资源处理器提供服务，
 * 没有控制器可以加条件注解。只关其中一个路径等于「关了一半」——页面 404 但 JS 还能下载。</p>
 *
 * <p>为什么直接写响应而不是 {@code throw new BizException(...)}：拦截器的 {@code preHandle}
 * 在静态资源处理器上抛出的异常不会走 {@code @RestControllerAdvice}（那套只对控制器方法生效），
 * 会一路冒到容器，浏览器拿到的是一张 500 白页。自己写响应体，状态码和结构都可控。</p>
 *
 * <p>用 404 而不是 403/503：对外部扫描来说，一个只提供 API 的实例本来就不该有这些路径，
 * 「不存在」比「存在但被禁止」少泄露部署形态；运维侧靠启动日志和配置就能知道是关着的。</p>
 */
@Slf4j
@Component
public class ConsoleGuardInterceptor implements HandlerInterceptor {

    private final boolean enabled;

    private final ObjectMapper objectMapper;

    public ConsoleGuardInterceptor(FileStorageProperties properties, ObjectMapper objectMapper) {
        this.enabled = properties.getConsole().isEnabled();
        this.objectMapper = objectMapper;
        if (!enabled) {
            log.info("Web 控制台：已关闭，仅提供 /api/** 与 /actuator/**");
            return;
        }
        // 页面是构建产物，不在 git 外的手工部署里：忘了构建时 jar 仍然能启动，只是页面 404，
        // 这行 WARN 就是给那种情况留的线索。产物由 TransferWebConfiguration 从 classpath:/console/ 映射。
        if (new ClassPathResource("console/index.html").exists()) {
            log.info("Web 控制台：已启用，{} 可访问（静态产物随 jar 发布）",
                    RequestPaths.appPrefix() + "/index.html");
        } else {
            log.warn("Web 控制台：已启用但找不到 console/index.html，页面会 404。"
                    + "打包前先执行 cd transfer-console && npm install && npm run build");
        }
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!enabled) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            objectMapper.writeValue(response.getWriter(),
                    ApiResult.fail(40410, "Web 控制台已关闭，本实例只提供 API 服务"));
            return false;
        }
        // 挂在模块前缀下时，/transfer 与 /transfer/ 都不对应具体资源（静态资源处理器不提供目录首页），
        // 这里补一次跳转，否则用户从菜单点进来看到的是 404。
        String prefix = RequestPaths.appPrefix();
        if (!prefix.isEmpty()) {
            String entry = request.getContextPath() + prefix;
            String uri = request.getRequestURI();
            if (entry.equals(uri) || (entry + "/").equals(uri)) {
                String location = entry + "/index.html";
                String query = request.getQueryString();
                response.setStatus(HttpServletResponse.SC_FOUND);
                response.setHeader(HttpHeaders.LOCATION, query == null || query.isBlank()
                        ? location : location + "?" + query);
                return false;
            }
        }
        return true;
    }
}
