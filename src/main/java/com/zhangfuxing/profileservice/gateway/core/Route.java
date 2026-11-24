package com.zhangfuxing.profileservice.gateway.core;

import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 运行期路由：由接口配置编译而来，持有路径模板、方法集合与媒体类型集合。
 */
public final class Route {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    /**
     * 匹配优先级：字面量越多、通配符越少，越先匹配。
     * 同一个路径被多条规则命中时，由该顺序决定谁生效。
     */
    public static final Comparator<Route> SPECIFICITY_ORDER =
            Comparator.comparingInt(Route::specificity).reversed()
                    .thenComparing(route -> route.endpoint.getPath());

    private final EndpointDefinition endpoint;

    private final Set<String> methods;

    private final List<MediaType> consumes;

    private final List<MediaType> produces;

    private final int specificity;

    public Route(EndpointDefinition endpoint) {
        this.endpoint = endpoint;
        this.methods = new LinkedHashSet<>();
        for (String method : endpoint.getMethods()) {
            if (method != null && !method.isBlank()) {
                methods.add(method.trim().toUpperCase(Locale.ROOT));
            }
        }
        this.consumes = parseMediaTypes(endpoint.getConsumes());
        this.produces = parseMediaTypes(endpoint.getProduces());
        this.specificity = calculateSpecificity(endpoint.getPath());
    }

    public EndpointDefinition endpoint() {
        return endpoint;
    }

    public Set<String> methods() {
        return methods;
    }

    public List<MediaType> consumes() {
        return consumes;
    }

    public List<MediaType> produces() {
        return produces;
    }

    public int specificity() {
        return specificity;
    }

    public boolean matchesPath(String path) {
        return PATH_MATCHER.match(endpoint.getPath(), path);
    }

    public Map<String, String> extractVariables(String path) {
        Map<String, String> variables = PATH_MATCHER.extractUriTemplateVariables(endpoint.getPath(), path);
        Map<String, String> decoded = new LinkedHashMap<>();
        variables.forEach((name, value) -> {
            try {
                decoded.put(name, UriUtils.decode(value, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ex) {
                decoded.put(name, value);
            }
        });
        return decoded;
    }

    /**
     * 方法是否被允许。GET 路由同时允许 HEAD（HTTP 语义要求）。
     */
    public boolean allowsMethod(String method) {
        if (methods.isEmpty()) {
            return true;
        }
        if (methods.contains(method)) {
            return true;
        }
        return "HEAD".equals(method) && methods.contains("GET");
    }

    public String allowedMethods() {
        if (methods.isEmpty()) {
            return "*";
        }
        Set<String> all = new LinkedHashSet<>(methods);
        if (all.contains("GET")) {
            all.add("HEAD");
        }
        return String.join(", ", all);
    }

    public boolean acceptsContentType(MediaType requestType) {
        if (consumes.isEmpty()) {
            return true;
        }
        if (requestType == null) {
            return false;
        }
        return consumes.stream().anyMatch(type -> type.isCompatibleWith(requestType));
    }

    public boolean producesCompatibleWith(MediaType acceptedType) {
        if (produces.isEmpty()) {
            return true;
        }
        return produces.stream().anyMatch(type -> acceptedType.isCompatibleWith(type));
    }

    public String producedMediaTypes() {
        List<String> values = new ArrayList<>();
        produces.forEach(type -> values.add(type.toString()));
        return String.join(", ", values);
    }

    private static List<MediaType> parseMediaTypes(List<String> values) {
        List<MediaType> result = new ArrayList<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            result.add(MediaType.parseMediaType(value.trim()));
        }
        return result;
    }

    private static int calculateSpecificity(String path) {
        if (path == null) {
            return 0;
        }
        int literals = 0;
        int wildcards = 0;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '*' || c == '{') {
                wildcards++;
            } else if (c != '}' && c != '/') {
                literals++;
            }
        }
        return literals - wildcards * 20;
    }
}
