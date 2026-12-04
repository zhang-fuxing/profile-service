package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.db.QueryExecutor;
import com.zhangfuxing.profileservice.gateway.render.BodyRenderer;
import com.zhangfuxing.profileservice.gateway.render.ResponseRendererRegistry;
import com.zhangfuxing.profileservice.gateway.request.GatewayParamResolver;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContextFactory;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.support.GatewayAttributes;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

/**
 * 单次请求执行链：
 * <ol>
 *     <li>构建上下文（请求体、头、Cookie、查询串）</li>
 *     <li>解析并校验入参</li>
 *     <li>匹配场景 / 选择响应变体</li>
 *     <li>写状态码、响应头、Content-Type</li>
 *     <li>交给具体渲染器输出响应体</li>
 * </ol>
 */
@Component
public class GatewayEndpointExecutor {

    private final GatewayRequestContextFactory contextFactory;

    private final GatewayParamResolver paramResolver;

    private final ScenarioSelector scenarioSelector;

    private final ResponseRendererRegistry rendererRegistry;

    private final PlaceholderResolver placeholderResolver;

    private final RuntimeControls runtimeControls;

    private final StateStore stateStore;

    private final EndpointAccessGuard accessGuard;

    private final QueryExecutor queryExecutor;

    public GatewayEndpointExecutor(GatewayRequestContextFactory contextFactory,
                                   GatewayParamResolver paramResolver,
                                   ScenarioSelector scenarioSelector,
                                   ResponseRendererRegistry rendererRegistry,
                                   PlaceholderResolver placeholderResolver,
                                   RuntimeControls runtimeControls,
                                   StateStore stateStore,
                                   EndpointAccessGuard accessGuard,
                                   QueryExecutor queryExecutor) {
        this.contextFactory = contextFactory;
        this.paramResolver = paramResolver;
        this.scenarioSelector = scenarioSelector;
        this.rendererRegistry = rendererRegistry;
        this.placeholderResolver = placeholderResolver;
        this.runtimeControls = runtimeControls;
        this.stateStore = stateStore;
        this.accessGuard = accessGuard;
        this.queryExecutor = queryExecutor;
    }

    public void execute(RouteMatch match, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        EndpointDefinition endpoint = match.route().endpoint();
        if (!runtimeControls.isEnabled(endpoint.getId(), endpoint.isEnabled())) {
            throw new GatewayException(503, "ENDPOINT_DISABLED",
                    "接口已通过管理控制台关闭: " + endpoint.getId());
        }
        accessGuard.check(endpoint, request);
        request.setAttribute(GatewayAttributes.ENDPOINT_ID, endpoint.getId());

        GatewayRequestContext context = contextFactory.create(endpoint, request, match.pathVariables());
        paramResolver.resolve(context);

        // 数据源查询在参数解析之后、场景选择之前：绑定的参数已经过校验与类型转换，
        // 结果放进上下文后，响应模板与场景都可以直接引用 rows / row / count。
        if (endpoint.hasQuery()) {
            QueryExecutor.QueryResult result = queryExecutor.execute(endpoint, context);
            context.resultSetValues().putAll(result.asVariables());
        }

        ScenarioSelector.EffectiveResponse effective = scenarioSelector.select(endpoint, context);
        ResponseDefinition definition = effective.response();

        RuntimeControls.FaultDecision fault = runtimeControls.decide(request);
        long delayMs = effective.delayMs() + fault.delayMs();
        if (fault.error()) {
            sleep(delayMs);
            throw runtimeControls.error();
        }
        if (delayMs > 0) {
            sleep(delayMs);
        }

        if (definition.getStore() != null) {
            context.storeValues().putAll(stateStore.apply(definition.getStore(), context).values());
        }

        response.setStatus(definition.effectiveStatus());

        BodyRenderer renderer = rendererRegistry.get(definition.effectiveType());
        boolean contentTypeDeclared = false;
        for (Map.Entry<String, String> header : definition.getHeaders().entrySet()) {
            if (header.getKey() == null || header.getKey().isBlank()) {
                continue;
            }
            if (header.getKey().equalsIgnoreCase(HttpHeaders.CONTENT_TYPE)) {
                contentTypeDeclared = true;
            }
            response.setHeader(header.getKey(), placeholderResolver.render(header.getValue(), context));
        }

        if (!contentTypeDeclared) {
            String contentType = resolveContentType(definition, effective.mediaType(), renderer, context);
            if (contentType != null) {
                response.setContentType(contentType);
            }
        }

        renderer.render(definition, context, response);

        if (!response.isCommitted()) {
            response.flushBuffer();
        }
    }

    private String resolveContentType(ResponseDefinition definition,
                                      String variantMediaType,
                                      BodyRenderer renderer,
                                      GatewayRequestContext context) {
        String contentType = definition.getContentType() != null
                ? placeholderResolver.render(definition.getContentType(), context)
                : null;
        if (contentType == null || contentType.isBlank()) {
            contentType = variantMediaType;
        }
        if (contentType == null || contentType.isBlank()) {
            contentType = renderer.defaultContentType();
        }
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        if (renderer.textual() && definition.getCharset() != null && !definition.getCharset().isBlank()
                && !contentType.toLowerCase(Locale.ROOT).contains("charset")) {
            contentType = contentType + ";charset=" + definition.getCharset();
        }
        return contentType;
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new GatewayException(500, "DELAY_INTERRUPTED", "模拟延迟被中断", ex);
        }
    }
}
