package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 渲染器注册表：按 type 值查找实现。新增渲染器只需加一个 Spring Bean。
 */
@Component
public class ResponseRendererRegistry {

    private final Map<String, BodyRenderer> renderers = new LinkedHashMap<>();

    public ResponseRendererRegistry(List<BodyRenderer> beans) {
        for (BodyRenderer renderer : beans) {
            String type = renderer.type().toLowerCase(Locale.ROOT);
            BodyRenderer previous = renderers.putIfAbsent(type, renderer);
            if (previous != null) {
                throw new IllegalStateException("响应类型 " + type + " 存在多个渲染器: "
                        + previous.getClass().getName() + " / " + renderer.getClass().getName());
            }
        }
    }

    public BodyRenderer get(String type) {
        BodyRenderer renderer = renderers.get(type == null ? "" : type.toLowerCase(Locale.ROOT));
        if (renderer == null) {
            throw new GatewayException(500, "UNKNOWN_RESPONSE_TYPE",
                    "未注册的响应类型: " + type + "，可用 " + renderers.keySet());
        }
        return renderer;
    }

    public Set<String> types() {
        return renderers.keySet();
    }
}
