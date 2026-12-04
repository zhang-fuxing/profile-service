package com.zhangfuxing.profileservice.gateway.support;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.model.AccessDefinition;
import com.zhangfuxing.profileservice.gateway.model.AssertionDefinition;
import com.zhangfuxing.profileservice.gateway.model.ConditionDefinition;
import com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition;
import com.zhangfuxing.profileservice.gateway.model.DirectoryAuthDefinition;
import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.FileDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamLocation;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.model.ScenarioDefinition;
import com.zhangfuxing.profileservice.gateway.model.StoreDefinition;
import org.springframework.http.MediaType;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;

import java.nio.charset.Charset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 启动期配置校验。目标是「配置写错就不要启动」，把问题暴露在开发阶段而不是调用方联调阶段。
 *
 * <p>校验内容：必填字段、枚举取值、正则/日期格式可编译、路径与方法冲突、占位符语法与命名空间、
 * 响应体类型与内容是否匹配、文件响应是否给了路径等。</p>
 */
@Component
public class ConfigValidator {

    private static final Set<String> HTTP_METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE");

    private static final Set<String> RESPONSE_TYPES =
            Set.of("json", "xml", "text", "file", "directory", "echo", "redirect", "empty", "proxy");

    private static final Set<String> STORE_OPERATIONS =
            Set.of("list", "get", "create", "update", "delete");

    private static final Set<String> CONDITION_SOURCES =
            Set.of("header", "query", "path", "cookie", "form", "json", "xml", "body");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]*)}");

    private static final SpelExpressionParser SPEL_PARSER = new SpelExpressionParser();

    private static final Pattern PATH_VARIABLE = Pattern.compile("\\{([^/}:]+)(?::[^/}]+)?}");

    /** 模板引擎取值，spel 为默认，freemarker 用于结果集循环。 */
    private static final Set<String> TEMPLATE_ENGINES = Set.of("spel", "freemarker");

    /** 只用于编译校验 FreeMarker 模板语法，不做渲染。 */
    private static final freemarker.template.Configuration FREEMARKER_CHECK = createFreemarkerCheck();

    private final GatewayProperties properties;

    public ConfigValidator(GatewayProperties properties) {
        this.properties = properties;
    }

    /** 兼容旧调用：数据源只认 application.yml 里声明的。 */
    public List<String> validate(List<EndpointDefinition> endpoints) {
        return validate(endpoints, properties.getDatasources());
    }

    /**
     * 全量校验：接口 + 数据源。
     *
     * @param endpoints   接口定义
     * @param datasources 合并后的数据源声明（application.yml + 各接口文件）
     */
    public List<String> validate(List<EndpointDefinition> endpoints, List<DatasourceDefinition> datasources) {
        List<String> errors = new ArrayList<>();
        Set<String> declaredDatasources = validateDatasources(datasources, errors);
        if (endpoints == null || endpoints.isEmpty()) {
            return errors;
        }
        Map<String, EndpointDefinition> byId = new HashMap<>();
        Map<String, String> pathOwner = new HashMap<>();
        Map<String, Set<String>> pathMethods = new HashMap<>();

        for (EndpointDefinition endpoint : endpoints) {
            validateEndpoint(endpoint, errors, byId, pathOwner, pathMethods, declaredDatasources);
        }
        return errors;
    }

    /**
     * 数据源声明校验：名称必填且唯一、url 必填、驱动类可加载。
     *
     * @return 已声明的数据源名集合
     */
    private Set<String> validateDatasources(List<DatasourceDefinition> datasources, List<String> errors) {
        Set<String> names = new HashSet<>();
        if (datasources == null) {
            return names;
        }
        for (DatasourceDefinition datasource : datasources) {
            if (datasource == null) {
                errors.add("存在空的数据源定义");
                continue;
            }
            if (isBlank(datasource.getName())) {
                errors.add("数据源缺少 name（url=" + datasource.getUrl() + "）");
                continue;
            }
            String name = datasource.getName().trim();
            if (!names.add(name)) {
                errors.add("数据源名称重复: " + name);
            }
            if (isBlank(datasource.getUrl())) {
                errors.add(name + ": 数据源缺少 url");
            }
            String driver = datasource.getDriverClassName();
            if (!isBlank(driver)) {
                try {
                    Class.forName(driver.trim());
                } catch (ClassNotFoundException ex) {
                    errors.add(name + ": 驱动类不存在 " + driver
                            + "，请把对应 JDBC 驱动加入依赖（内置 SQLite / PostgreSQL / MySQL）");
                }
            }
            for (String key : datasource.getHikari().keySet()) {
                if (isBlank(key)) {
                    errors.add(name + ": hikari 池参数存在空键名");
                }
            }
        }
        return names;
    }

    private void validateEndpoint(EndpointDefinition endpoint,
                                  List<String> errors,
                                  Map<String, EndpointDefinition> byId,
                                  Map<String, String> pathOwner,
                                  Map<String, Set<String>> pathMethods,
                                  Set<String> declaredDatasources) {
        if (endpoint == null) {
            errors.add("存在空的接口定义");
            return;
        }
        if (isBlank(endpoint.getId())) {
            errors.add("接口缺少 id（path=" + endpoint.getPath() + "）");
            return;
        }
        String id = endpoint.getId().trim();
        EndpointDefinition previous = byId.putIfAbsent(id, endpoint);
        if (previous != null) {
            errors.add("接口 id 重复: " + id);
        }

        String path = endpoint.getPath();
        if (isBlank(path)) {
            errors.add(id + ": 缺少 path");
            return;
        }
        path = path.trim();
        if (!path.startsWith("/")) {
            errors.add(id + ": path 必须以 / 开头");
        }
        if (path.chars().anyMatch(Character::isWhitespace) || path.contains("?") || path.contains("#")) {
            errors.add(id + ": path 不能包含空白、? 或 #");
        }
        String adminPath = properties.getAdminPath();
        if (path.equals(adminPath) || path.startsWith(adminPath + "/")) {
            errors.add(id + ": path 不能占用管理端点前缀 " + adminPath);
        }

        Set<String> methods = new LinkedHashSet<>();
        for (String method : endpoint.getMethods()) {
            if (isBlank(method)) {
                errors.add(id + ": methods 中存在空值");
                continue;
            }
            String upper = method.trim().toUpperCase(Locale.ROOT);
            if (!HTTP_METHODS.contains(upper)) {
                errors.add(id + ": 不支持的 HTTP 方法 " + method);
            }
            methods.add(upper);
        }

        for (String mediaType : endpoint.getConsumes()) {
            checkMediaType(id + ": consumes", mediaType, errors);
        }
        for (String mediaType : endpoint.getProduces()) {
            checkMediaType(id + ": produces", mediaType, errors);
        }

        // 路由冲突检测：只有 enabled 的接口才注册路由，所以 disabled 的接口不参与本项判定，
        // 允许它与启用接口复用同一 path+method（常见于灰度切换、停用旧版本保留配置）。
        // {id} 与 {profileId} 视为同一路径。
        if (endpoint.isEnabled()) {
            String normalizedPath = PATH_VARIABLE.matcher(path).replaceAll("{}");
            Set<String> existingMethods = pathMethods.computeIfAbsent(normalizedPath, key -> new LinkedHashSet<>());
            Set<String> incoming = methods.isEmpty() ? Set.of("*") : methods;
            String conflictOwner = pathOwner.get(normalizedPath);
            if (conflictOwner != null && (existingMethods.contains("*") || incoming.contains("*")
                    || !Collections.disjoint(existingMethods, incoming))) {
                errors.add(id + ": 与方法冲突，与接口 " + conflictOwner + " 命中了同一路径 " + normalizedPath);
            }
            pathOwner.putIfAbsent(normalizedPath, id);
            existingMethods.addAll(incoming);
        }

        if (endpoint.getDelayMs() < 0) {
            errors.add(id + ": delay-ms 不能为负数");
        }
        validateAccess(id, endpoint.getAccess(), errors);
        validateAssertions(id, endpoint.getAssertions(), errors);

        Set<String> pathVariables = new HashSet<>();
        Matcher variableMatcher = PATH_VARIABLE.matcher(path);
        while (variableMatcher.find()) {
            pathVariables.add(variableMatcher.group(1));
        }
        Set<String> knownNames = new HashSet<>(pathVariables);

        Set<String> paramKeys = new HashSet<>();
        for (ParamDefinition param : endpoint.getRequest().getParams()) {
            if (param == null || isBlank(param.getName())) {
                errors.add(id + ": 存在未命名的入参");
                continue;
            }
            String paramName = param.getName().trim();
            knownNames.add(paramName);
            String key = (param.getIn() == null ? ParamLocation.QUERY : param.getIn()) + "." + paramName;
            if (!paramKeys.add(key)) {
                errors.add(id + ": 入参重复声明 " + key);
            }
            if (param.getIn() == ParamLocation.PATH && !pathVariables.contains(paramName)) {
                errors.add(id + ": PATH 入参 " + paramName + " 未出现在 path 模板中");
            }
            if (!isBlank(param.getPattern())) {
                try {
                    param.compiledPattern();
                } catch (Exception ex) {
                    errors.add(id + ": 入参 " + paramName + " 的 pattern 非法（请检查正则）");
                }
            }
            if (param.getMinLength() != null && param.getMaxLength() != null
                    && param.getMinLength() > param.getMaxLength()) {
                errors.add(id + ": 入参 " + paramName + " 的 min-length 大于 max-length");
            }
            if (param.getMin() != null && param.getMax() != null && param.getMin() > param.getMax()) {
                errors.add(id + ": 入参 " + paramName + " 的 min 大于 max");
            }
            if (!isBlank(param.getFormat())) {
                try {
                    DateTimeFormatter.ofPattern(param.getFormat());
                } catch (IllegalArgumentException ex) {
                    errors.add(id + ": 入参 " + paramName + " 的 format 非法: " + param.getFormat());
                }
            }
            if (param.getStatus() != null && (param.getStatus() < 400 || param.getStatus() > 599)) {
                errors.add(id + ": 入参 " + paramName + " 的 status 必须是 4xx/5xx");
            }
        }

        for (String header : endpoint.getRequest().getRequiredHeaders()) {
            if (isBlank(header)) {
                errors.add(id + ": required-headers 中存在空值");
            }
            knownNames.add(header.trim());
        }

        // 数据源查询：datasource 与 sql 必须成对出现，SQL 只读、参数必须已声明。
        // 必须放在 response 校验之前，这样 rows / row / count 才算「已知占位符」。
        String datasourceName = isBlank(endpoint.getDatasource()) ? null : endpoint.getDatasource().trim();
        String sql = endpoint.effectiveSql();
        if ((datasourceName == null) != (sql == null)) {
            errors.add(id + ": datasource 与 sql 必须同时配置，只配其中一项无法执行查询");
        }
        if (datasourceName != null) {
            if (!declaredDatasources.contains(datasourceName)) {
                errors.add(id + ": 引用了未声明的数据源 " + datasourceName
                        + "，已声明: " + (declaredDatasources.isEmpty() ? "无" : declaredDatasources));
            }
            String sqlProblem = com.zhangfuxing.profileservice.gateway.db.SqlGuards.check(sql);
            if (sqlProblem != null) {
                errors.add(id + ": " + sqlProblem);
            } else {
                for (String bind : com.zhangfuxing.profileservice.gateway.db.SqlGuards.bindNames(sql)) {
                    if (!knownNames.contains(bind)) {
                        errors.add(id + ": SQL 绑定参数 #{" + bind + "} 未在 request.params 中声明");
                    }
                }
            }
            // 声明了查询后，rows / row / count / truncated 可直接在模板里引用。
            knownNames.addAll(PlaceholderSyntax.QUERY_VARIABLES);
        }
        if (endpoint.getMaxRows() < 0) {
            errors.add(id + ": max-rows 不能为负数");
        }
        if (endpoint.getQueryTimeoutSeconds() < 0) {
            errors.add(id + ": query-timeout-seconds 不能为负数");
        }

        validateResponse(endpoint.getResponse(), id + ": response", path, methods, knownNames, errors);

        for (ScenarioDefinition scenario : endpoint.getScenarios()) {
            if (scenario == null) {
                errors.add(id + ": 存在空的场景定义");
                continue;
            }
            String label = id + ": 场景[" + (isBlank(scenario.getName()) ? "未命名" : scenario.getName()) + "]";
            if (scenario.getWhen().isEmpty()) {
                errors.add(label + " 至少要有一个 when 条件，否则会无条件命中");
            }
            for (ConditionDefinition condition : scenario.getWhen()) {
                validateCondition(condition, label, errors);
            }
            if (scenario.getDelayMs() != null && scenario.getDelayMs() < 0) {
                errors.add(label + " 的 delay-ms 不能为负数");
            }
            if (scenario.getResponse() != null) {
                validateResponse(scenario.getResponse(), label + ".response", path, methods, knownNames, errors);
            }
        }
    }

    private void validateAccess(String id, AccessDefinition access, List<String> errors) {
        if (access == null) {
            return;
        }
        if (!access.isConfigured()) {
            errors.add(id + ": access 未配置任何有效规则（token / basic / allow-ips 至少一项）");
            return;
        }
        if (access.getBasicUsername() != null && !access.getBasicUsername().isBlank()
                && (access.getBasicPassword() == null || access.getBasicPassword().isBlank())) {
            errors.add(id + ": access.basic-password 缺失");
        }
        if (access.getBasicPassword() != null && !access.getBasicPassword().isBlank()
                && (access.getBasicUsername() == null || access.getBasicUsername().isBlank())) {
            errors.add(id + ": access.basic-username 缺失");
        }
        for (String ip : access.allowIps()) {
            if (ip == null || ip.isBlank()) {
                errors.add(id + ": access.allow-ips 中存在空值");
            }
        }
    }

    private void validateAssertions(String id, AssertionDefinition assertions, List<String> errors) {
        if (assertions == null) {
            return;
        }
        if (!assertions.isConfigured()) {
            errors.add(id + ": assertions 未配置任何有效断言");
            return;
        }
        if (assertions.getStatus() != null
                && (assertions.getStatus() < 100 || assertions.getStatus() > 599)) {
            errors.add(id + ": assertions.status 必须是 100-599");
        }
        if (assertions.getMaxDurationMs() != null && assertions.getMaxDurationMs() < 0) {
            errors.add(id + ": assertions.max-duration-ms 不能为负数");
        }
        for (String value : assertions.bodyContains()) {
            if (value == null || value.isBlank()) {
                errors.add(id + ": assertions.body-contains 中存在空值");
            }
        }
        for (String value : assertions.bodyNotContains()) {
            if (value == null || value.isBlank()) {
                errors.add(id + ": assertions.body-not-contains 中存在空值");
            }
        }
    }

    private void validateResponse(ResponseDefinition response,
                                  String where,
                                  String path,
                                  Set<String> methods,
                                  Set<String> knownNames,
                                  List<String> errors) {
        if (response == null) {
            errors.add(where + ": 缺少 response 定义");
            return;
        }
        if (response.getStatus() != null && (response.getStatus() < 100 || response.getStatus() > 599)) {
            errors.add(where + ": status 必须在 100-599 之间");
        }
        if (!isBlank(response.getCharset())) {
            try {
                Charset.forName(response.getCharset());
            } catch (Exception ex) {
                errors.add(where + ": charset 非法: " + response.getCharset());
            }
        }

        for (Map.Entry<String, String> header : response.getHeaders().entrySet()) {
            if (isBlank(header.getKey())) {
                errors.add(where + ": 响应头名不能为空");
                continue;
            }
            checkPlaceholders(header.getValue(), where + ".headers[" + header.getKey() + "]", knownNames, errors);
        }

        if (response.hasVariants()) {
            if (response.getJson() != null || response.getXml() != null
                    || (response.getBody() != null && !response.getBody().isBlank())) {
                errors.add(where + ": 配置 variants 时外层 body/json/xml 不会生效，请放到具体变体内");
            }
            for (Map.Entry<String, ResponseDefinition> variant : response.getVariants().entrySet()) {
                checkMediaType(where + ".variants", variant.getKey(), errors);
                if (variant.getValue() == null) {
                    errors.add(where + ".variants[" + variant.getKey() + "]: 缺少响应定义");
                    continue;
                }
                validateResponse(variant.getValue(),
                        where + ".variants[" + variant.getKey() + "]", path, methods, knownNames, errors);
            }
            return;
        }

        String type = response.effectiveType();
        if (!RESPONSE_TYPES.contains(type)) {
            errors.add(where + ": 不支持的响应类型 " + type + "，可选 " + RESPONSE_TYPES);
            return;
        }

        String label = where + "(" + type + ")";
        switch (type) {
            case "json" -> {
                if (response.getJson() == null && isBlank(response.getBody())) {
                    errors.add(label + ": 需要配置 json 或 body");
                }
                if (response.getJson() != null) {
                    walkTreeTexts(response.getJson(), label + ".json", knownNames, errors);
                }
            }
            case "xml" -> {
                if (response.getXml() == null && isBlank(response.getBody())) {
                    errors.add(label + ": 需要配置 xml 或 body");
                }
                if (response.getXml() != null) {
                    Object xml = response.getXml();
                    if (!(xml instanceof Map<?, ?> map) || map.size() != 1) {
                        errors.add(label + ": xml 顶层必须是单键对象，作为根元素");
                    } else {
                        Object rootName = map.keySet().iterator().next();
                        if (!isXmlName(String.valueOf(rootName))) {
                            errors.add(label + ": XML 根元素名非法: " + rootName);
                        }
                    }
                    if (!isXmlName(response.getXmlItemName())) {
                        errors.add(label + ": xml-item-name 非法: " + response.getXmlItemName());
                    }
                    walkTreeTexts(response.getXml(), label + ".xml", knownNames, errors);
                }
            }
            case "file" -> {
                FileDefinition file = response.getFile();
                if (file == null || isBlank(file.getPath())) {
                    errors.add(label + ": 需要配置 file.path");
                } else {
                    checkPlaceholders(file.getPath(), label + ".file.path", knownNames, errors);
                    checkPlaceholders(file.getFilename(), label + ".file.filename", knownNames, errors);
                    if (!isBlank(file.getEncoding())) {
                        try {
                            java.nio.charset.Charset.forName(file.getEncoding().trim());
                        } catch (Exception ex) {
                            errors.add(label + ": 不支持的文件编码 " + file.getEncoding());
                        }
                    }
                }
            }
            case "directory" -> {
                DirectoryDefinition directory = response.getDirectory();
                if (directory == null || isBlank(directory.getPath())) {
                    errors.add(label + ": 需要配置 directory.path");
                } else {
                    checkPlaceholders(directory.getPath(), label + ".directory.path", knownNames, errors);
                    if (directory.getPath().trim().startsWith("classpath:")) {
                        errors.add(label + ": directory.path 只支持文件系统路径，不支持 classpath:");
                    }
                }
                if (directory != null && directory.getMaxEntries() < 1) {
                    errors.add(label + ": directory.max-entries 必须大于 0");
                }
                if (directory != null && directory.getMaxFileBytes() < 0) {
                    errors.add(label + ": directory.max-file-bytes 不能为负数");
                }
                if (directory != null && directory.getMaxZipBytes() < 0) {
                    errors.add(label + ": directory.max-zip-bytes 不能为负数");
                }
                if (directory != null && directory.getMaxUploadBytes() < 0) {
                    errors.add(label + ": directory.max-upload-bytes 不能为负数");
                }
                if (directory != null && (directory.isUpload() || directory.isMkdir() || directory.isAuthConfigured())
                        && !methods.isEmpty() && !methods.contains("POST")) {
                    errors.add(label + ": 开启 directory.upload / directory.mkdir / directory.auth 后，"
                            + "methods 必须包含 POST（上传、新建目录与登录都通过 POST 提交）");
                }
                if (directory != null && directory.getAuth() != null) {
                    DirectoryAuthDefinition auth = directory.getAuth();
                    if (auth.isPartiallyConfigured()) {
                        errors.add(label + ": directory.auth 的 username 与 password 必须同时配置，"
                                + "只配一项无法登录；都不配置表示公开访问");
                    }
                    if (auth.getSessionTtlMinutes() <= 0) {
                        errors.add(label + ": directory.auth.session-ttl-minutes 必须大于 0");
                    }
                }
                if (directory != null && directory.getTransfer() != null) {
                    DirectoryDefinition.TransferOptions transfer = directory.getTransfer();
                    if (isBlank(transfer.getRootId())) {
                        errors.add(label + ": directory.transfer.root-id 不能为空，"
                                + "且必须与 file.storage.safe-roots[].id 一致");
                    }
                    if (transfer.getMode() != null && !"chunked".equalsIgnoreCase(transfer.getMode())
                            && !"proxy".equalsIgnoreCase(transfer.getMode())) {
                        errors.add(label + ": directory.transfer.mode 只支持 chunked 或 proxy");
                    }
                    if (transfer.getChunkSize() < 0) {
                        errors.add(label + ": directory.transfer.chunk-size 不能为负数");
                    }
                }
                if (!path.endsWith("/**")) {
                    errors.add(label + ": 使用 directory 响应时 path 必须以 /** 结尾，"
                            + "才能把子路径映射到目录内文件");
                }
                if (response.getFile() != null) {
                    errors.add(label + ": directory 响应不能再配置 file");
                }
                if (response.getJson() != null || response.getXml() != null
                        || (response.getBody() != null && !response.getBody().isBlank())) {
                    errors.add(label + ": directory 响应内容由目录实时生成，不能再配置 body/json/xml");
                }
            }
            case "redirect" -> {
                if (isBlank(response.getLocation())) {
                    errors.add(label + ": 需要配置 location");
                }
            }
            case "proxy" -> {
                if (response.getProxy() == null || isBlank(response.getProxy().getBaseUrl())) {
                    errors.add(label + ": 需要配置 proxy.base-url");
                } else {
                    checkPlaceholders(response.getProxy().getBaseUrl(), label + ".proxy.base-url", knownNames, errors);
                    checkPlaceholders(response.getProxy().getPath(), label + ".proxy.path", knownNames, errors);
                    if (response.getProxy().getTimeoutMs() < 200) {
                        errors.add(label + ": proxy.timeout-ms 不能小于 200");
                    }
                }
                if (response.getJson() != null || response.getXml() != null
                        || (response.getBody() != null && !response.getBody().isBlank())) {
                    errors.add(label + ": proxy 响应由上游决定，不能再配置 body/json/xml");
                }
            }
            default -> {
                // text / echo / empty 不需要额外校验
            }
        }

        if (response.getStore() != null) {
            validateStore(response.getStore(), label + ".store", errors);
        }

        validateTemplate(response, label, knownNames, errors);
        checkPlaceholders(response.getLocation(), label + ".location", knownNames, errors);
    }

    /**
     * 模板引擎校验：spel 走原有占位符检查，freemarker 只做语法编译检查。
     * 两条路径不交叉——FreeMarker 模板里的 {@code <#list>} 不是占位符，不能被当成未知变量报错。
     */
    private void validateTemplate(ResponseDefinition response,
                                  String where,
                                  Set<String> knownNames,
                                  List<String> errors) {
        String engine = response.effectiveTemplate();
        if (!TEMPLATE_ENGINES.contains(engine)) {
            errors.add(where + ": 不支持的模板引擎 " + response.getTemplate() + "，可选 " + TEMPLATE_ENGINES);
            return;
        }
        if (response.usesFreemarker()) {
            if (isBlank(response.getBody())) {
                errors.add(where + ": template=freemarker 需要配置 body");
                return;
            }
            if (response.getJson() != null || response.getXml() != null) {
                errors.add(where + ": template=freemarker 时内容要写在 body 里，"
                        + "结构化 json/xml 不参与 FreeMarker 渲染");
            }
            String syntaxError = checkFreemarker(response.getBody());
            if (syntaxError != null) {
                errors.add(where + ".body: FreeMarker 模板语法错误 " + syntaxError);
            }
            return;
        }
        checkPlaceholders(response.getBody(), where + ".body", knownNames, errors);
    }

    /** 编译一遍模板只校验语法，不渲染、不需要数据模型。 */
    private String checkFreemarker(String template) {
        try {
            new freemarker.template.Template("check", new java.io.StringReader(template), FREEMARKER_CHECK);
            return null;
        } catch (Exception ex) {
            return ex.getMessage();
        }
    }

    /** 语法检查专用的 FreeMarker 配置：与运行期保持一致的关键开关，避免「校验通过但运行报错」。 */
    private static freemarker.template.Configuration createFreemarkerCheck() {
        freemarker.template.Configuration configuration =
                new freemarker.template.Configuration(freemarker.template.Configuration.VERSION_2_3_34);
        configuration.setDefaultEncoding("UTF-8");
        configuration.setNumberFormat("computer");
        configuration.setBooleanFormat("true,false");
        configuration.setClassicCompatible(true);
        configuration.setTemplateExceptionHandler(
                freemarker.template.TemplateExceptionHandler.RETHROW_HANDLER);
        configuration.setLogTemplateExceptions(false);
        return configuration;
    }

    private void validateStore(StoreDefinition store, String where, List<String> errors) {
        if (isBlank(store.getName())) {
            errors.add(where + ": 缺少 name");
        }
        String operation = store.getOperation() == null
                ? "list" : store.getOperation().trim().toLowerCase(Locale.ROOT);
        if (!STORE_OPERATIONS.contains(operation)) {
            errors.add(where + ": 不支持的操作 " + store.getOperation() + "，可用 " + STORE_OPERATIONS);
        }
        if (("get".equals(operation) || "update".equals(operation) || "delete".equals(operation))
                && isBlank(store.getKey())) {
            errors.add(where + ": " + operation + " 需要配置 key（定位参数名）");
        }
    }

    private void validateCondition(ConditionDefinition condition, String where, List<String> errors) {
        if (condition == null) {
            errors.add(where + ": 存在空的条件");
            return;
        }
        String source = isBlank(condition.getSource())
                ? "header" : condition.getSource().trim().toLowerCase(Locale.ROOT);
        if (!CONDITION_SOURCES.contains(source)) {
            errors.add(where + ": 条件来源非法 " + condition.getSource());
            return;
        }
        if (!"body".equals(source) && isBlank(condition.getKey())) {
            errors.add(where + ": 条件缺少 key");
        }
        if (!isBlank(condition.getMatches())) {
            try {
                condition.compiledPattern();
            } catch (Exception ex) {
                errors.add(where + ": 条件正则非法 " + condition.getMatches());
            }
        }
        boolean emptyCondition = isBlank(condition.getValue())
                && isBlank(condition.getMatches())
                && condition.getExists() == null
                && (condition.getIn() == null || condition.getIn().isEmpty());
        if (emptyCondition) {
            errors.add(where + ": 条件至少需要 value / matches / exists / in 之一");
        }
    }

    private void checkMediaType(String where, String mediaType, List<String> errors) {
        if (isBlank(mediaType)) {
            errors.add(where + ": 媒体类型不能为空");
            return;
        }
        try {
            MediaType.parseMediaType(mediaType);
        } catch (Exception ex) {
            errors.add(where + ": 媒体类型非法 " + mediaType);
        }
    }

    private void checkPlaceholders(String text, String where, Set<String> knownNames, List<String> errors) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder remaining = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            remaining.append(text, last, matcher.start());
            last = matcher.end();
            String expression = matcher.group(1).trim();
            if (expression.isEmpty()) {
                errors.add(where + ": 存在空占位符 ${}");
                continue;
            }
            validateExpression(expression, where, knownNames, errors);
        }
        remaining.append(text, last, text.length());
        if (remaining.indexOf("${") >= 0) {
            errors.add(where + ": 占位符缺少右花括号");
        }
    }

    private void validateExpression(String expression, String where, Set<String> knownNames, List<String> errors) {
        String expr = expression;
        int defaultIndex = expr.indexOf(":-");
        if (defaultIndex > 0 && !expr.startsWith(PlaceholderSyntax.FAKE_DATE)) {
            expr = expr.substring(0, defaultIndex).trim();
        }
        if (expr.isEmpty()) {
            errors.add(where + ": 占位符表达式为空");
            return;
        }
        if (expr.startsWith(PlaceholderSyntax.SPEL)) {
            String spel = expr.substring(PlaceholderSyntax.SPEL.length()).trim();
            if (spel.isEmpty()) {
                errors.add(where + ": SpEL 表达式为空");
                return;
            }
            try {
                SPEL_PARSER.parseExpression(spel);
            } catch (Exception ex) {
                errors.add(where + ": SpEL 表达式无法解析 " + spel + "，原因: "
                        + ex.getMessage());
            }
            return;
        }
        if (expr.startsWith(PlaceholderSyntax.FAKE)) {
            String kind = expr.substring(PlaceholderSyntax.FAKE.length());
            if (!kind.equals("name") && !kind.equals("phone") && !kind.equals("id-card")
                    && !kind.startsWith("date:")) {
                errors.add(where + ": fake 占位符仅支持 name/phone/id-card/date:±n，收到 " + expr);
            }
            return;
        }
        if (expr.startsWith(PlaceholderSyntax.NOW_PATTERN)) {
            try {
                DateTimeFormatter.ofPattern(expr.substring(PlaceholderSyntax.NOW_PATTERN.length()));
            } catch (Exception ex) {
                errors.add(where + ": 时间格式非法 " + expr);
            }
            return;
        }
        if (expr.startsWith(PlaceholderSyntax.RANDOM_INT)) {
            String range = expr.substring(PlaceholderSyntax.RANDOM_INT.length());
            String[] parts = range.split(",");
            if (parts.length != 2) {
                errors.add(where + ": random-int 需要 min,max 两个参数");
                return;
            }
            try {
                int min = Integer.parseInt(parts[0].trim());
                int max = Integer.parseInt(parts[1].trim());
                if (min > max) {
                    errors.add(where + ": random-int 的 min 大于 max");
                }
            } catch (NumberFormatException ex) {
                errors.add(where + ": random-int 参数必须是整数");
            }
            return;
        }
        if (expr.startsWith(PlaceholderSyntax.RANDOM)) {
            try {
                Integer.parseInt(expr.substring(PlaceholderSyntax.RANDOM.length()));
            } catch (NumberFormatException ex) {
                errors.add(where + ": random 需要位数，如 ${random:6}");
            }
            return;
        }
        if (PlaceholderSyntax.BUILTINS.contains(expr)) {
            return;
        }
        int dot = expr.indexOf('.');
        if (dot > 0) {
            String namespace = expr.substring(0, dot);
            if (!PlaceholderSyntax.NAMESPACES.contains(namespace)) {
                errors.add(where + ": 未知占位符命名空间 ${" + expression + "}，可用 "
                        + PlaceholderSyntax.NAMESPACES);
                return;
            }
            return;
        }
        if (!knownNames.contains(expr)) {
            errors.add(where + ": 未知占位符 ${" + expression + "}，请在 request.params 中声明，或使用命名空间");
        }
    }

    private void walkTreeTexts(Object node, String where, Set<String> knownNames, List<String> errors) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                walkTreeTexts(entry.getValue(), where + "." + entry.getKey(), knownNames, errors);
            }
        } else if (node instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                walkTreeTexts(list.get(i), where + "[" + i + "]", knownNames, errors);
            }
        } else if (node instanceof String text) {
            checkPlaceholders(text, where, knownNames, errors);
        }
    }

    private boolean isXmlName(String name) {
        return name != null && name.matches("[A-Za-z_][A-Za-z0-9._-]*");
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
