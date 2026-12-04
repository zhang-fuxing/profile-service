package com.zhangfuxing.profileservice.gateway.config;

import com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从应用配置与外部 YAML 文件加载接口定义。
 *
 * <p>YAML → 模型使用独立的 ObjectMapper：kebab-case 命名、枚举大小写不敏感、
 * 未知字段直接报错（配置拼错时能立刻发现）。</p>
 */
@Component
public class EndpointConfigLoader {

    private static final Logger log = LoggerFactory.getLogger(EndpointConfigLoader.class);

    private final GatewayProperties properties;

    private final ApplicationContext applicationContext;

    private final ObjectMapper yamlMapper;

    private volatile String lastFingerprint = "";

    public EndpointConfigLoader(GatewayProperties properties, ApplicationContext applicationContext) {
        this.properties = properties;
        this.applicationContext = applicationContext;
        this.yamlMapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE)
                .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }

    /**
     * 加载全部接口定义。内联配置优先于文件，文件之间按文件名排序，保证加载顺序稳定。
     */
    public LoadResult load() {
        List<EndpointDefinition> endpoints = new ArrayList<>();
        List<DatasourceDefinition> datasources = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Map<String, String> endpointSources = new LinkedHashMap<>();

        datasources.addAll(resolveDatasources(properties.getDatasources(),
                "application.yml#gateway.datasources", warnings));

        if (properties.getEndpoints() != null && !properties.getEndpoints().isEmpty()) {
            endpoints.addAll(properties.getEndpoints());
            sources.add("application.yml#gateway.endpoints");
            for (EndpointDefinition endpoint : properties.getEndpoints()) {
                rememberSource(endpointSources, endpoint, "application.yml#gateway.endpoints");
            }
        }

        for (String location : properties.getEndpointFiles()) {
            if (location == null || location.isBlank()) {
                continue;
            }
            Resource[] resources;
            try {
                resources = applicationContext.getResources(location.trim());
            } catch (IOException ex) {
                throw new IllegalStateException("无法读取接口配置文件: " + location, ex);
            }
            if (resources.length == 0) {
                warnings.add("接口配置文件无匹配: " + location);
                continue;
            }
            Arrays.sort(resources, Comparator.comparing(EndpointConfigLoader::safeName));
            for (Resource resource : resources) {
                parseResource(resource, endpoints, datasources, sources, warnings, endpointSources);
            }
        }

        this.lastFingerprint = computeFingerprint();
        return new LoadResult(endpoints, sources, warnings, lastFingerprint, endpointSources, datasources);
    }

    /**
     * 解析一段接口 YAML 文本，不落盘、不加载到注册表。供管理台编辑后的校验使用。
     */
    public EndpointFile parseContent(String content, String sourceName) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("接口配置文件为空: " + sourceName);
        }
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(content);
        if (root == null) {
            throw new IllegalArgumentException("接口配置文件为空: " + sourceName);
        }
        if (!(root instanceof java.util.Map<?, ?>)) {
            throw new IllegalArgumentException("顶层必须是对象，并使用 endpoints 列表，例如：\nendpoints:\n  - id: demo");
        }
        EndpointFile file = yamlMapper.convertValue(root, EndpointFile.class);
        List<String> warnings = new ArrayList<>();
        file.setDatasources(resolveDatasources(file.getDatasources(), sourceName, warnings));
        return file;
    }

    /**
     * 解析数据源里的环境占位符 {@code ${KEY:默认值}}。
     * 只在这里解析一次：连接串属于部署期配置，不能被请求参数影响。
     * 占位符无法解析时保留原文并给出告警，具体连接失败会在第一次查询时暴露。
     */
    private List<DatasourceDefinition> resolveDatasources(List<DatasourceDefinition> definitions,
                                                          String source,
                                                          List<String> warnings) {
        if (definitions == null || definitions.isEmpty()) {
            return new ArrayList<>();
        }
        org.springframework.core.env.Environment environment = applicationContext.getEnvironment();
        List<DatasourceDefinition> resolved = new ArrayList<>();
        for (DatasourceDefinition definition : definitions) {
            if (definition == null) {
                warnings.add(source + ": 存在空的数据源定义");
                continue;
            }
            definition.setUrl(environment.resolvePlaceholders(definition.getUrl() == null ? "" : definition.getUrl()));
            definition.setUsername(resolveOptional(environment, definition.getUsername()));
            definition.setPassword(resolveOptional(environment, definition.getPassword()));
            if (definition.getUrl().contains("${")) {
                warnings.add(source + ": 数据源 " + definition.getName()
                        + " 的 url 仍有未解析的占位符，请检查环境变量");
            }
            resolved.add(definition);
        }
        return resolved;
    }

    private String resolveOptional(org.springframework.core.env.Environment environment, String value) {
        return value == null ? null : environment.resolvePlaceholders(value);
    }

    /**
     * 计算配置文件指纹（路径 + 修改时间 + 大小），用于热加载时判断是否需要重新解析。
     */
    public String currentFingerprint() {
        return computeFingerprint();
    }

    private void parseResource(Resource resource,
                               List<EndpointDefinition> endpoints,
                               List<DatasourceDefinition> datasources,
                               List<String> sources,
                               List<String> warnings,
                               Map<String, String> endpointSources) {
        String name = safeName(resource);
        try (InputStream inputStream = resource.getInputStream()) {
            Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(inputStream);
            if (root == null) {
                warnings.add("接口配置文件为空: " + name);
                return;
            }
            if (!(root instanceof java.util.Map<?, ?>)) {
                throw new IllegalStateException("顶层必须是对象，并使用 endpoints 列表，例如：\nendpoints:\n  - id: demo");
            }
            EndpointFile file = yamlMapper.convertValue(root, EndpointFile.class);
            file.setDatasources(resolveDatasources(file.getDatasources(), name, warnings));
            endpoints.addAll(file.getEndpoints());
            datasources.addAll(file.getDatasources());
            for (EndpointDefinition endpoint : file.getEndpoints()) {
                rememberSource(endpointSources, endpoint, name);
            }
            sources.add(name);
            log.debug("loaded {} endpoints and {} datasources from {}",
                    file.getEndpoints().size(), file.getDatasources().size(), name);
        } catch (IOException ex) {
            throw new IllegalStateException("读取接口配置文件失败: " + name, ex);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("解析接口配置文件失败: " + name + " -> " + ex.getMessage(), ex);
        }
    }

    private String computeFingerprint() {
        StringBuilder fingerprint = new StringBuilder();
        for (String location : properties.getEndpointFiles()) {
            if (location == null || location.isBlank()) {
                continue;
            }
            try {
                for (Resource resource : applicationContext.getResources(location.trim())) {
                    fingerprint.append(safeName(resource))
                            .append('|')
                            .append(resource.lastModified())
                            .append('|')
                            .append(resource.contentLength())
                            .append(';');
                }
            } catch (IOException ex) {
                fingerprint.append("unreadable:").append(location).append(';');
            }
        }
        return fingerprint.toString();
    }

    private static String safeName(Resource resource) {
        try {
            String filename = resource.getFilename();
            return filename == null ? resource.getDescription() : filename;
        } catch (Exception ex) {
            return "unknown-resource";
        }
    }

    /** 管理台展示用的来源名，与 {@code sourceFile} 保持一致。 */
    public static String sourceName(Resource resource) {
        return safeName(resource);
    }

    private static void rememberSource(Map<String, String> endpointSources,
                                       EndpointDefinition endpoint,
                                       String source) {
        if (endpoint != null && endpoint.getId() != null && !endpoint.getId().isBlank()) {
            endpointSources.put(endpoint.getId(), source);
        }
    }

    /**
     * 一次加载的结果。
     *
     * @param endpoints 接口定义
     * @param sources   实际加载的来源（文件/内联）
     * @param warnings  非致命问题，例如文件不存在
     * @param fingerprint 配置指纹
     * @param endpointSources 接口 id → 来源文件名（内联配置为 application.yml#gateway.endpoints）
     * @param datasources 合并后的数据源声明（application.yml 在前，文件按文件名顺序）
     */
    public record LoadResult(List<EndpointDefinition> endpoints,
                             List<String> sources,
                             List<String> warnings,
                             String fingerprint,
                             Map<String, String> endpointSources,
                             List<DatasourceDefinition> datasources) {
    }
}
