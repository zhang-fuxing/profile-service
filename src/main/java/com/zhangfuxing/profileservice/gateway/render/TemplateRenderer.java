package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import org.springframework.stereotype.Component;

/**
 * 响应体模板渲染入口：按 {@code template} 选择 FreeMarker 或原有占位符引擎。
 *
 * <p>这样各渲染器不需要知道引擎细节，新增引擎时只改这一处。</p>
 */
@Component
public class TemplateRenderer {

    private final PlaceholderResolver placeholderResolver;

    private final FreemarkerTemplateEngine freemarkerEngine;

    public TemplateRenderer(PlaceholderResolver placeholderResolver, FreemarkerTemplateEngine freemarkerEngine) {
        this.placeholderResolver = placeholderResolver;
        this.freemarkerEngine = freemarkerEngine;
    }

    /** 渲染响应定义的 body。 */
    public String render(ResponseDefinition definition, GatewayRequestContext context) {
        return render(definition, definition == null ? null : definition.getBody(), context);
    }

    /**
     * 渲染任意模板文本。
     *
     * @param definition 提供模板引擎选择，可为 null（按占位符处理）
     * @param template   模板文本
     * @param context    请求上下文
     */
    public String render(ResponseDefinition definition, String template, GatewayRequestContext context) {
        if (template == null) {
            return null;
        }
        if (definition != null && definition.usesFreemarker()) {
            return freemarkerEngine.render(template, context);
        }
        return placeholderResolver.render(template, context);
    }
}
