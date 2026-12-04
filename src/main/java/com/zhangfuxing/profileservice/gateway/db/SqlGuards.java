package com.zhangfuxing.profileservice.gateway.db;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL 安全护栏：配置里的 SQL 只允许「单条只读查询」，参数一律走 {@code #{}} 预编译绑定。
 *
 * <p>刻意做成保守的静态检查，宁可拒绝一些合法但少见的写法，也不把可写语句放进联调网关：</p>
 * <ul>
 *     <li>首词必须是 {@code select} 或 {@code with}；</li>
 *     <li>除结尾外不允许出现分号，挡住 {@code select 1; drop table x} 这类多语句；</li>
 *     <li>出现 {@code ${...}} 直接拒绝——那是字符串拼接，正是注入的入口。</li>
 * </ul>
 */
public final class SqlGuards {

    /** 绑定参数：{@code #{name}}。 */
    private static final Pattern BIND = Pattern.compile("#\\{\\s*([A-Za-z_][A-Za-z0-9_.\\-]*)\\s*}");

    /** 字符串拼接式占位符，出现即视为不安全。 */
    private static final Pattern STRING_TEMPLATE = Pattern.compile("\\$\\{");

    /** SQL 长度上限，避免把整份文件塞进一条语句。 */
    private static final int MAX_SQL_LENGTH = 100_000;

    /** 单引号用码值表示：源码里写 {@code '\\''} 容易在转义环节被写坏。 */
    private static final char SINGLE_QUOTE = 39;

    /** 双引号（标识符引用）。 */
    private static final char DOUBLE_QUOTE = 34;

    private SqlGuards() {
    }

    /**
     * 校验 SQL 是否为单条只读查询。
     *
     * @return 错误说明；合法时返回 {@code null}
     */
    public static String check(String sql) {
        if (sql == null || sql.isBlank()) {
            return "SQL 不能为空";
        }
        if (sql.length() > MAX_SQL_LENGTH) {
            return "SQL 过长，最多 " + MAX_SQL_LENGTH + " 个字符";
        }
        String stripped = stripComments(sql);
        if (STRING_TEMPLATE.matcher(stripped).find()) {
            return "SQL 中禁止使用 ${...} 拼接参数，请改用 #{参数名} 预编译绑定";
        }
        if (stripped.chars().filter(ch -> ch == ';').count() > 1) {
            return "只允许执行单条 SQL，不能包含多个语句";
        }
        String body = stripped.trim();
        while (body.endsWith(";")) {
            body = body.substring(0, body.length() - 1).trim();
        }
        if (body.isEmpty()) {
            return "SQL 不能为空";
        }
        if (body.contains(";")) {
            return "只允许执行单条 SQL，不能包含多个语句";
        }
        String firstWord = body.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (!"select".equals(firstWord) && !"with".equals(firstWord)) {
            return "只允许只读查询（select / with），收到 " + firstWord
                    + "；需要写入请显式设置 datasource.read-only: false 并使用后续版本提供的能力";
        }
        return null;
    }

    /**
     * 按出现顺序提取 {@code #{}} 中的参数名（含重复，调用方按顺序绑定）。
     */
    public static List<String> bindNames(String sql) {
        List<String> names = new ArrayList<>();
        if (sql == null) {
            return names;
        }
        Matcher matcher = BIND.matcher(sql);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /**
     * 把 {@code #{name}} 换成 JDBC 的 {@code ?}，同时按顺序返回参数名。
     * 这是「配置可读 + 执行参数化」的关键一步：请求值永远只进占位符，不进 SQL 文本。
     */
    public static ParsedSql prepare(String sql) {
        List<String> names = new ArrayList<>();
        if (sql == null) {
            return new ParsedSql("", names);
        }
        Matcher matcher = BIND.matcher(sql);
        StringBuilder prepared = new StringBuilder(sql.length());
        while (matcher.find()) {
            names.add(matcher.group(1));
            matcher.appendReplacement(prepared, Matcher.quoteReplacement("?"));
        }
        matcher.appendTail(prepared);
        return new ParsedSql(prepared.toString(), names);
    }

    /**
     * 预编译后的 SQL 与按顺序的绑定参数名。
     */
    public record ParsedSql(String sql, List<String> binds) {
    }

    /**
     * 去掉行注释（双短横线起头）与块注释，保留字符串字面量内容。
     */
    public static String stripComments(String sql) {
        StringBuilder result = new StringBuilder(sql.length());
        boolean inSingle = false;
        boolean inDouble = false;
        int index = 0;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            char next = index + 1 < sql.length() ? sql.charAt(index + 1) : '\0';
            if (inSingle) {
                result.append(current);
                if (current == SINGLE_QUOTE) {
                    inSingle = false;
                }
                index++;
                continue;
            }
            if (inDouble) {
                result.append(current);
                if (current == '"') {
                    inDouble = false;
                }
                index++;
                continue;
            }
            if (current == SINGLE_QUOTE) {
                inSingle = true;
                result.append(current);
                index++;
                continue;
            }
            if (current == '"') {
                inDouble = true;
                result.append(current);
                index++;
                continue;
            }
            if (current == '-' && next == '-') {
                while (index < sql.length() && sql.charAt(index) != '\n') {
                    index++;
                }
                result.append(' ');
                continue;
            }
            if (current == '/' && next == '*') {
                int end = sql.indexOf("*/", index + 2);
                index = end < 0 ? sql.length() : end + 2;
                result.append(' ');
                continue;
            }
            result.append(current);
            index++;
        }
        return result.toString();
    }
}
