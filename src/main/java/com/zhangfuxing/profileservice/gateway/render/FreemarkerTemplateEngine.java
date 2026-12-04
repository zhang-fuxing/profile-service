package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import freemarker.cache.StringTemplateLoader;
import freemarker.core.TemplateClassResolver;
import freemarker.template.Configuration;
import freemarker.template.Template;
import freemarker.template.TemplateExceptionHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * FreeMarker 文本模板渲染，用于「查询结果集循环/取变量」这类需要逻辑的响应体。
 *
 * <p>与 {@code ${...}} 占位符体系的关系：只有 {@code response.template: freemarker} 的端点走这里，
 * 其余端点保持原有占位符 + SpEL 语义，互不影响。数据模型同时暴露请求上下文
 * （params/query/header/...）与查询结果（rows/row/count/truncated）。</p>
 *
 * <p>刻意启用 {@code classic_compatible}：缺失变量渲染为空串、布尔直接输出 true/false，
 * 更接近占位符使用习惯，也避免 JSON 模板里因一个空字段整条响应 500。</p>
 */
@Component
public class FreemarkerTemplateEngine {

    /** 模板缓存上限，防止频繁热加载把模板对象越攒越多。 */
    private static final int MAX_CACHED_TEMPLATES = 256;

    private final Configuration configuration;

    private final ObjectMapper objectMapper;

    /** key 为模板文本本身：配置一变 key 就变，天然不会读到旧模板。 */
    private final Map<String, Template> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Template> eldest) {
            return size() > MAX_CACHED_TEMPLATES;
        }
    };

    public FreemarkerTemplateEngine(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.configuration = new Configuration(Configuration.VERSION_2_3_34);
        this.configuration.setDefaultEncoding("UTF-8");
        this.configuration.setTemplateLoader(new StringTemplateLoader());
        // 数字按「计算机格式」输出：1000 而不是 1,000，保证拼出来的 JSON 合法。
        this.configuration.setNumberFormat("computer");
        this.configuration.setBooleanFormat("true,false");
        this.configuration.setClassicCompatible(true);
        this.configuration.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        this.configuration.setLogTemplateExceptions(false);
        this.configuration.setWrapUncheckedExceptions(true);
        // 模板来自配置文件，禁用 ?new 等可执行任意类的内建函数，避免配置被当成代码执行入口。
        this.configuration.setNewBuiltinClassResolver(TemplateClassResolver.SAFER_RESOLVER);
    }

    /**
     * 渲染模板。
     *
     * @param template 模板文本（配置里的 {@code body}）
     * @param context  请求上下文，含查询结果
     */
    public String render(String template, GatewayRequestContext context) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        Template compiled = compile(template);
        StringWriter writer = new StringWriter(template.length() + 256);
        try {
            compiled.process(buildModel(context), writer);
        } catch (Exception ex) {
            throw new GatewayException(500, "TEMPLATE_RENDER_FAILED",
                    "FreeMarker 模板渲染失败（接口 " + context.endpoint().getId() + "）: " + ex.getMessage(), ex);
        }
        return writer.toString();
    }

    /** 编译并缓存模板；语法错误在这里暴露成可定位的提示。 */
    private Template compile(String template) {
        synchronized (cache) {
            Template cached = cache.get(template);
            if (cached != null) {
                return cached;
            }
            try {
                Template compiled = new Template("inline-" + Integer.toHexString(template.hashCode()),
                        new java.io.StringReader(template), configuration);
                cache.put(template, compiled);
                return compiled;
            } catch (Exception ex) {
                throw new GatewayException(500, "INVALID_TEMPLATE",
                        "FreeMarker 模板语法错误: " + ex.getMessage(), ex);
            }
        }
    }

    /**
     * 构建数据模型：请求侧变量与查询结果平铺到根，模板里可直接写
     * {@code ${rows}}、{@code <#list rows as r>}、{@code ${r.username}}。
     */
    private Map<String, Object> buildModel(GatewayRequestContext context) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("params", context.params());
        model.put("query", context.query());
        model.put("queryValues", context.queryValues());
        model.put("path", context.pathVariables());
        model.put("header", context.headers());
        model.put("cookies", context.cookies());
        model.put("form", context.form());
        model.put("json", jsonModel(context));
        model.put("body", context.rawBodyText());
        model.put("method", context.request() == null ? null : context.request().getMethod());
        model.put("traceId", context.traceId());
        model.put("now", java.time.LocalDateTime.now()
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
        model.putAll(context.storeValues());
        // 查询结果最后放入：rows/row/count 优先于 store 的同名值。
        model.putAll(context.resultSetValues());
        return model;
    }

    /** JSON 请求体转成 Map/List，模板里用 {@code ${json.user.name}} 访问。 */
    private Object jsonModel(GatewayRequestContext context) {
        if (context.json() == null || context.json().isNull() || context.json().isMissingNode()) {
            return null;
        }
        try {
            return objectMapper.convertValue(context.json(), Object.class);
        } catch (Exception ex) {
            return null;
        }
    }
}
