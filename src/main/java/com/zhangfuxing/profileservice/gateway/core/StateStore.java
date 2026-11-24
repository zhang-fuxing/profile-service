package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.model.StoreDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 有状态 CRUD 的内存实现：create/list/get/update/delete 共用一份集合，
 * 响应模板通过 ${store.item} / ${store.items} / ${store.count} 读取结果。
 */
@Component
public class StateStore {

    private final ObjectMapper objectMapper;

    private final Map<String, StoreData> stores = new ConcurrentHashMap<>();

    public StateStore(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public StoreResult apply(StoreDefinition definition, GatewayRequestContext context) {
        if (definition.getName() == null || definition.getName().isBlank()) {
            throw new GatewayException(500, "INVALID_STORE", "store 缺少 name");
        }
        StoreData data = stores.computeIfAbsent(definition.getName().trim(), key -> new StoreData());
        String operation = definition.getOperation() == null
                ? "list" : definition.getOperation().trim().toLowerCase(Locale.ROOT);
        Map<String, Object> values = new LinkedHashMap<>();
        switch (operation) {
            case "list" -> {
                List<Map<String, Object>> items = new ArrayList<>(data.items.values());
                values.put("items", items);
                values.put("count", items.size());
            }
            case "get", "update", "delete" -> {
                String key = key(definition, context);
                synchronized (data) {
                    Map<String, Object> item = data.items.get(key);
                    if (item == null) {
                        throw new GatewayException(404, "STORE_ITEM_NOT_FOUND",
                                "集合 " + definition.getName() + " 中不存在 " + key);
                    }
                    if ("delete".equals(operation)) {
                        data.items.remove(key);
                    } else if ("update".equals(operation)) {
                        Map<String, Object> patch = body(context);
                        if (patch == null) {
                            throw new GatewayException(400, "STORE_BODY_REQUIRED", "update 需要 JSON 请求体");
                        }
                        item.putAll(patch);
                        data.items.put(key, item);
                    }
                    values.put("item", item);
                    values.put("count", data.items.size());
                }
            }
            case "create" -> {
                Map<String, Object> body = body(context);
                if (body == null) {
                    throw new GatewayException(400, "STORE_BODY_REQUIRED", "create 需要 JSON 请求体");
                }
                String idField = definition.getIdField() == null || definition.getIdField().isBlank()
                        ? "id" : definition.getIdField().trim();
                if (body.get(idField) == null || String.valueOf(body.get(idField)).isBlank()) {
                    body.put(idField, String.valueOf(data.sequence.incrementAndGet()));
                }
                String key = String.valueOf(body.get(idField));
                synchronized (data) {
                    data.items.put(key, body);
                    values.put("item", body);
                    values.put("count", data.items.size());
                }
            }
            default -> throw new GatewayException(500, "INVALID_STORE",
                    "不支持的 store 操作: " + definition.getOperation() + "，可用 list/get/create/update/delete");
        }
        return new StoreResult(values);
    }

    public Map<String, Integer> sizes() {
        Map<String, Integer> result = new LinkedHashMap<>();
        stores.forEach((name, data) -> result.put(name, data.items.size()));
        return result;
    }

    public void clearAll() {
        stores.clear();
    }

    public boolean clear(String name) {
        return stores.remove(name) != null;
    }

    private String key(StoreDefinition definition, GatewayRequestContext context) {
        String name = definition.getKey() == null || definition.getKey().isBlank()
                ? "id" : definition.getKey().trim();
        String value = context.stringValue("path", name);
        if (value == null) {
            value = context.stringValue("query", name);
        }
        if (value == null) {
            value = context.stringValue("header", name);
        }
        if (value == null) {
            value = context.stringValue("form", name);
        }
        if (value == null || value.isBlank()) {
            throw new GatewayException(400, "STORE_KEY_REQUIRED", "缺少定位参数 " + name);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(GatewayRequestContext context) {
        if (context.json() == null || !context.json().isObject()) {
            return null;
        }
        return objectMapper.convertValue(context.json(), Map.class);
    }

    private static final class StoreData {

        private final Map<String, Map<String, Object>> items = new ConcurrentHashMap<>();

        private final AtomicLong sequence = new AtomicLong();
    }

    /**
     * 本次存储操作的结果，会写入请求上下文供占位符使用。
     */
    public record StoreResult(Map<String, Object> values) {
    }
}
