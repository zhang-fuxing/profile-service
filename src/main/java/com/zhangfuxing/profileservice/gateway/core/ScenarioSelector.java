package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.model.ConditionDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.model.ScenarioDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 场景选择与内容协商：先按剧本命中，再按 Accept 选择 variants，最后得出本次要写出的响应与延迟。
 */
@Component
public class ScenarioSelector {

    public EffectiveResponse select(EndpointDefinition endpoint, GatewayRequestContext context) {
        ResponseDefinition response = endpoint.getResponse();
        long delayMs = endpoint.getDelayMs();

        for (ScenarioDefinition scenario : endpoint.getScenarios()) {
            if (scenario == null || !matches(scenario, context)) {
                continue;
            }
            if (scenario.getDelayMs() != null) {
                delayMs = scenario.getDelayMs();
            }
            if (scenario.getResponse() != null) {
                response = scenario.getResponse();
            }
            break;
        }

        String mediaType = null;
        if (response.hasVariants()) {
            Map.Entry<String, ResponseDefinition> selected = negotiate(response.getVariants(), context.request());
            if (selected == null) {
                throw new GatewayException(406, "NOT_ACCEPTABLE",
                        "无可匹配的响应变体，Accept=" + context.request().getHeader(HttpHeaders.ACCEPT));
            }
            mediaType = selected.getKey();
            response = ResponseDefinitions.inherit(response, selected.getValue());
        }
        return new EffectiveResponse(response, mediaType, delayMs);
    }

    private boolean matches(ScenarioDefinition scenario, GatewayRequestContext context) {
        for (ConditionDefinition condition : scenario.getWhen()) {
            if (!matches(condition, context)) {
                return false;
            }
        }
        return true;
    }

    private boolean matches(ConditionDefinition condition, GatewayRequestContext context) {
        if (condition == null) {
            return false;
        }
        String source = condition.getSource() == null || condition.getSource().isBlank()
                ? "header" : condition.getSource().trim().toLowerCase(Locale.ROOT);
        String value = context.stringValue(source, condition.getKey());

        boolean present = value != null && !value.isEmpty();
        if (condition.getExists() != null) {
            if (condition.getExists() != present) {
                return false;
            }
            // exists: false 命中时后面的取值判定不再适用
            if (!present) {
                return true;
            }
        }
        if (value == null) {
            return false;
        }
        if (condition.getValue() != null) {
            boolean equal = condition.isIgnoreCase()
                    ? value.equalsIgnoreCase(condition.getValue())
                    : value.equals(condition.getValue());
            if (!equal) {
                return false;
            }
        }
        if (condition.getMatches() != null && !condition.getMatches().isBlank()) {
            Pattern pattern = condition.compiledPattern();
            Matcher matcher = pattern.matcher(value);
            if (!matcher.matches()) {
                return false;
            }
        }
        if (condition.getIn() != null && !condition.getIn().isEmpty()) {
            boolean contained = condition.getIn().stream().anyMatch(candidate -> condition.isIgnoreCase()
                    ? candidate != null && candidate.equalsIgnoreCase(value)
                    : candidate != null && candidate.equals(value));
            if (!contained) {
                return false;
            }
        }
        return true;
    }

    private Map.Entry<String, ResponseDefinition> negotiate(Map<String, ResponseDefinition> variants,
                                                            HttpServletRequest request) {
        if (variants == null || variants.isEmpty()) {
            return null;
        }
        String acceptHeader = request.getHeader(HttpHeaders.ACCEPT);
        if (acceptHeader == null || acceptHeader.isBlank()) {
            return variants.entrySet().iterator().next();
        }
        List<MediaType> acceptedTypes;
        try {
            acceptedTypes = MediaType.parseMediaTypes(acceptHeader);
        } catch (Exception ex) {
            return variants.entrySet().iterator().next();
        }
        for (MediaType acceptedType : acceptedTypes) {
            if (acceptedType.getQualityValue() <= 0) {
                continue;
            }
            for (Map.Entry<String, ResponseDefinition> variant : variants.entrySet()) {
                MediaType variantType;
                try {
                    variantType = MediaType.parseMediaType(variant.getKey());
                } catch (Exception ex) {
                    continue;
                }
                if (acceptedType.isCompatibleWith(variantType)) {
                    return variant;
                }
            }
        }
        return null;
    }

    /**
     * 本次响应的最终定义。
     *
     * @param response 响应定义（已完成变体合并）
     * @param mediaType 变体媒体类型，非变体响应为 null
     * @param delayMs 生效延迟
     */
    public record EffectiveResponse(ResponseDefinition response, String mediaType, long delayMs) {
    }
}
