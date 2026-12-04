package com.zhangfuxing.profileservice.gateway.request;

import com.zhangfuxing.profileservice.gateway.model.ParamDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamLocation;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import com.zhangfuxing.profileservice.gateway.support.PlaceholderSyntax;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * {@code ${spel: ...}} 表达式求值。
 *
 * <p>标准 SpEL 允许方法调用、类型引用和运算符，能力接近一段脚本。它只适合内部可信配置：
 * 不要把可被外部人员修改的 YAML 交给本服务加载。</p>
 */
@Component
public class SpelEvaluator {

    private final SpelExpressionParser parser = new SpelExpressionParser();

    private final ObjectMapper objectMapper;

    public SpelEvaluator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Object evaluate(String expression, GatewayRequestContext context) {
        String expr = expression == null ? "" : expression.trim();
        if (expr.isEmpty()) {
            throw new GatewayException(500, "SPEL_ERROR", "SpEL 表达式为空");
        }
        try {
            StandardEvaluationContext evaluation = new StandardEvaluationContext();
            evaluation.setVariable("params", context.params());
            evaluation.setVariable("query", resolvedValues(ParamLocation.QUERY, context.query(), context));
            evaluation.setVariable("queryValues", context.queryValues());
            evaluation.setVariable("path", resolvedValues(ParamLocation.PATH, context.pathVariables(), context));
            evaluation.setVariable("header", resolvedValues(ParamLocation.HEADER, context.headers(), context));
            evaluation.setVariable("headers", resolvedValues(ParamLocation.HEADER, context.headers(), context));
            evaluation.setVariable("cookie", resolvedValues(ParamLocation.COOKIE, context.cookies(), context));
            evaluation.setVariable("cookies", resolvedValues(ParamLocation.COOKIE, context.cookies(), context));
            evaluation.setVariable("form", resolvedValues(ParamLocation.FORM, context.form(), context));
            evaluation.setVariable("json", jsonPayload(context));
            evaluation.setVariable("xml", context.xmlRoot());
            evaluation.setVariable("body", context.rawBodyText());
            evaluation.setVariable("store", context.storeValues());
            evaluation.setVariable("traceId", context.traceId());
            evaluation.setVariable("uuid", UUID.randomUUID().toString());
            evaluation.setVariable("timestamp", System.currentTimeMillis());
            evaluation.setVariable("now", LocalDateTime.now());
            evaluation.setVariable("today", LocalDate.now());
            evaluation.setVariable("request", requestInfo(context));
            evaluation.setVariable("endpoint", endpointInfo(context));
            return parser.parseExpression(expr).getValue(evaluation);
        } catch (Exception ex) {
            throw new GatewayException(500, "SPEL_ERROR",
                    "SpEL 表达式执行失败: ${" + PlaceholderSyntax.SPEL
                            + " " + expr + "}，接口 " + context.endpoint().getId()
                            + "：" + ex.getMessage());
        }
    }

    /**
     * 在原始来源上覆盖已声明参数的生效值，使 {@code #query['x']} 与 {@code ${query.x}}
     * 一样包含默认值与类型转换。
     */
    private Map<String, Object> resolvedValues(ParamLocation location,
                                               Map<String, ?> raw,
                                               GatewayRequestContext context) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (raw != null) {
            values.putAll(raw);
        }
        for (ParamDefinition param : context.endpoint().getRequest().getParams()) {
            if (param.getIn() == location && param.getName() != null) {
                values.put(param.getName(), context.effectiveValue(location, param.getName()));
            }
        }
        return values;
    }

    private Object jsonPayload(GatewayRequestContext context) {
        JsonNode json = context.json();
        if (json == null || json.isNull() || json.isMissingNode()) {
            return null;
        }
        return objectMapper.convertValue(json, Object.class);
    }

    private Map<String, Object> requestInfo(GatewayRequestContext context) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("method", context.request().getMethod());
        info.put("uri", context.request().getRequestURI());
        info.put("queryString", context.request().getQueryString());
        info.put("remoteAddr", context.request().getRemoteAddr());
        return info;
    }

    private Map<String, Object> endpointInfo(GatewayRequestContext context) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", context.endpoint().getId());
        info.put("path", context.endpoint().getPath());
        return info;
    }
}
