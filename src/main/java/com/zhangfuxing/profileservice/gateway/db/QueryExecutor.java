package com.zhangfuxing.profileservice.gateway.db;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 执行端点声明的只读 SQL，并把结果整理成模板可直接消费的结构。
 *
 * <p>约束：</p>
 * <ul>
 *     <li>SQL 必须通过 {@link SqlGuards} 校验（单条 select/with）；</li>
 *     <li>参数只认 {@code #{name}}，从已解析的入参取值走预编译绑定，请求内容不会拼进 SQL 文本；</li>
 *     <li>行数超过端点 {@code max-rows} 时截断并标记 {@code truncated}，避免大表把堆打满。</li>
 * </ul>
 */
@Component
public class QueryExecutor {

    /** 单个字符串列的取值上限，防止一张表里塞了整篇文档把响应撑爆。 */
    private static final int MAX_TEXT_LENGTH = 64 * 1024;

    private final DatasourceRegistry datasourceRegistry;

    private final GatewayProperties properties;

    public QueryExecutor(DatasourceRegistry datasourceRegistry, GatewayProperties properties) {
        this.datasourceRegistry = datasourceRegistry;
        this.properties = properties;
    }

    /**
     * 执行端点查询。
     *
     * @param endpoint 声明了 datasource 与 sql 的端点
     * @param context  已完成入参解析的请求上下文
     */
    public QueryResult execute(EndpointDefinition endpoint, GatewayRequestContext context) {
        String sql = endpoint.effectiveSql();
        String problem = SqlGuards.check(sql);
        if (problem != null) {
            throw new GatewayException(500, "INVALID_SQL",
                    "接口 " + endpoint.getId() + " 的 SQL 不合法: " + problem);
        }
        DataSource dataSource = datasourceRegistry.require(endpoint.getDatasource());
        int maxRows = effectiveMaxRows(endpoint);
        int timeoutSeconds = effectiveTimeoutSeconds(endpoint);
        // #{name} → ?：SQL 文本里只剩占位符，请求值走 setObject 绑定。
        SqlGuards.ParsedSql parsed = SqlGuards.prepare(sql);

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(parsed.sql())) {
            applyReadOnly(connection, endpoint.getDatasource());
            statement.setQueryTimeout(timeoutSeconds);
            // 多取一行用于判断「被截断」，避免把整表读出来才知道超了。
            statement.setMaxRows(maxRows + 1);
            bind(statement, parsed.binds(), context);
            try (ResultSet resultSet = statement.executeQuery()) {
                return read(resultSet, maxRows);
            }
        } catch (SQLException ex) {
            throw new GatewayException(502, "QUERY_FAILED",
                    "接口 " + endpoint.getId() + " 查询失败: " + brief(ex.getMessage()), ex);
        }
    }

    /**
     * 按数据源声明把连接标记为只读。部分驱动（如 SQLite）不支持该操作，
     * 这里静默跳过——真正的只读保证来自 {@link SqlGuards} 的语句检查。
     */
    private void applyReadOnly(Connection connection, String datasourceName) {
        if (!datasourceRegistry.isReadOnly(datasourceName)) {
            return;
        }
        try {
            connection.setReadOnly(true);
        } catch (SQLException ignored) {
            // 驱动不支持只读连接，交给 SQL 静态校验兜底
        }
    }

    /**
     * 按 {@code #{}} 出现顺序绑定参数；未声明的参数在配置校验阶段已被拦下，
     * 这里再兜一层，绑定 null 而不是抛 NPE。
     */
    private void bind(PreparedStatement statement, List<String> names, GatewayRequestContext context) throws SQLException {
        for (int index = 0; index < names.size(); index++) {
            Object value = context.params().get(names.get(index));
            if (value == null) {
                statement.setObject(index + 1, null);
            } else {
                statement.setObject(index + 1, value);
            }
        }
    }

    /**
     * 读取结果集：列名大小写不敏感（Oracle/金仓返回大写列名时，模板里写小写也能取到）。
     */
    private QueryResult read(ResultSet resultSet, int maxRows) throws SQLException {
        ResultSetMetaData meta = resultSet.getMetaData();
        int columnCount = meta.getColumnCount();
        List<String> labels = new ArrayList<>(columnCount);
        for (int column = 1; column <= columnCount; column++) {
            String label = meta.getColumnLabel(column);
            if (label == null || label.isBlank()) {
                label = meta.getColumnName(column);
            }
            labels.add(label == null ? "column" + column : label);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        boolean truncated = false;
        while (resultSet.next()) {
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            Map<String, Object> row = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (int column = 1; column <= columnCount; column++) {
                row.put(labels.get(column - 1), normalize(resultSet.getObject(column)));
            }
            rows.add(row);
        }
        return new QueryResult(rows, rows.size(), truncated);
    }

    /**
     * 把 JDBC 类型收敛成 JSON / 模板友好的类型：大对象转文本或 Base64，日期转 ISO 字符串。
     */
    private Object normalize(Object value) throws SQLException {
        if (value == null) {
            return null;
        }
        if (value instanceof Clob clob) {
            long length = Math.min(clob.length(), MAX_TEXT_LENGTH);
            return clob.getSubString(1, (int) length);
        }
        if (value instanceof java.sql.Blob blob) {
            int length = (int) Math.min(blob.length(), MAX_TEXT_LENGTH);
            return Base64.getEncoder().encodeToString(blob.getBytes(1, length));
        }
        if (value instanceof byte[] bytes) {
            return Base64.getEncoder().encodeToString(bytes);
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime().toString();
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof java.sql.Time time) {
            return time.toLocalTime().toString();
        }
        if (value instanceof java.sql.Array array) {
            Object content = array.getArray();
            if (content instanceof Object[] items) {
                List<Object> list = new ArrayList<>(items.length);
                for (Object item : items) {
                    list.add(normalize(item));
                }
                return list;
            }
            return content;
        }
        if (value instanceof java.sql.SQLXML sqlxml) {
            return sqlxml.getString();
        }
        if (value instanceof String text) {
            return text.length() > MAX_TEXT_LENGTH ? text.substring(0, MAX_TEXT_LENGTH) : text;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        return String.valueOf(value);
    }

    /** 端点级 max-rows，未配置时用全局默认值。 */
    private int effectiveMaxRows(EndpointDefinition endpoint) {
        int configured = endpoint.getMaxRows();
        if (configured > 0) {
            return configured;
        }
        int fallback = properties.getDatasourceDefaults().getMaxRows();
        return fallback > 0 ? fallback : 1000;
    }

    /** 端点级查询超时，未配置时用全局默认值。 */
    private int effectiveTimeoutSeconds(EndpointDefinition endpoint) {
        int configured = endpoint.getQueryTimeoutSeconds();
        if (configured > 0) {
            return configured;
        }
        int fallback = properties.getDatasourceDefaults().getQueryTimeoutSeconds();
        return fallback > 0 ? fallback : 10;
    }

    /** 错误消息截断，避免把驱动返回的长串（可能含连接信息）整段回给调用方。 */
    private String brief(String message) {
        if (message == null) {
            return "未知错误";
        }
        String singleLine = message.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= 300 ? singleLine : singleLine.substring(0, 300) + "...";
    }

    /**
     * 查询结果。{@code row} 由调用方从 {@code rows} 派生，这里只保留原始集合与统计。
     *
     * @param rows      行数据，列名大小写不敏感
     * @param count     实际返回行数
     * @param truncated 是否因 max-rows 被截断
     */
    public record QueryResult(List<Map<String, Object>> rows, int count, boolean truncated) {

        /** 空结果，供没有声明查询的端点使用。 */
        public static QueryResult empty() {
            return new QueryResult(List.of(), 0, false);
        }

        /** 首行；没有数据时返回空 Map，模板里 `${row.xxx}` 得到空串而不是报错。 */
        public Map<String, Object> firstRow() {
            return rows.isEmpty() ? new LinkedHashMap<>() : rows.get(0);
        }

        /** 转成模板上下文：rows / row / count / truncated。 */
        public Map<String, Object> asVariables() {
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("rows", rows);
            variables.put("row", firstRow());
            variables.put("count", count);
            variables.put("truncated", truncated);
            return variables;
        }
    }
}
