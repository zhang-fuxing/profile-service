package com.zhangfuxing.profileservice.gateway.support;

import java.util.Set;

/**
 * 占位符语法的单一事实来源：解析器与配置校验器共用这里的命名空间、内置函数名和带参前缀，
 * 避免新增函数时两边各写一份字符串导致漂移。
 */
public final class PlaceholderSyntax {

    public static final String PARAMS = "params.";
    public static final String QUERY = "query.";
    public static final String PATH = "path.";
    public static final String STORE = "store.";
    public static final String ROW = "row.";
    public static final String HEADER = "header.";
    public static final String COOKIE = "cookie.";
    public static final String FORM = "form.";
    public static final String JSON = "json.";
    public static final String XML = "xml.";
    public static final String FILE = "file.";
    public static final String ENDPOINT = "endpoint.";

    public static final String FAKE = "fake:";
    public static final String FAKE_DATE = "fake:date:";
    public static final String NOW_PATTERN = "now:";
    public static final String RANDOM = "random:";
    public static final String RANDOM_INT = "random-int:";
    public static final String SPEL = "spel:";

    public static final String UUID = "uuid";
    public static final String SEQ = "seq";
    public static final String TIMESTAMP = "timestamp";
    public static final String TRACE_ID = "traceId";
    public static final String TRACE_ID_ALIAS = "trace-id";
    public static final String REQUEST_ID = "requestId";
    public static final String BODY = "body";
    public static final String METHOD = "method";
    public static final String PATH_URI = "path";
    public static final String QUERY_STRING = "queryString";
    public static final String NOW = "now";

    /** 点号命名空间（不含点），用于校验器识别 {@code 前缀.字段} 形式。 */
    public static final Set<String> NAMESPACES = Set.of(
            "params", "query", "path", "store", "row", "header", "cookie", "form", "json", "xml", "file", "endpoint");

    /** 数据源查询注入的裸变量名，声明了 {@code datasource} 的端点可直接引用。 */
    public static final Set<String> QUERY_VARIABLES = Set.of("rows", "row", "count", "truncated");

    /** 无参数内置函数名，新增时必须同时登记到解析器与配置校验器。 */
    public static final Set<String> BUILTINS = Set.of(
            UUID, SEQ, TIMESTAMP, TRACE_ID, TRACE_ID_ALIAS, REQUEST_ID,
            BODY, METHOD, PATH_URI, QUERY_STRING, NOW);

    private PlaceholderSyntax() {
    }
}
