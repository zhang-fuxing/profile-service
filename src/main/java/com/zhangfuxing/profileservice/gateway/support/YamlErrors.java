package com.zhangfuxing.profileservice.gateway.support;

import java.util.Locale;

import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/**
 * 把 SnakeYAML / Jackson 的英文异常翻译成带行号的中文提示。
 *
 * <p>YAML 对缩进极敏感，原始报错形如 {@code mapping values are not allowed here in 'reader', line 12, column 9}
 * 对使用者不直观；这里统一抽取问题行、问题列与原文片段，并给出针对缩进的猜测。</p>
 */
public final class YamlErrors {

    /** 片段截断长度，避免整行超长内容灌进响应。 */
    private static final int SNIPPET_LIMIT = 160;

    private YamlErrors() {
    }

    /**
     * 解析异常，返回可定位的问题描述；无法定位的行列记为 0，但仍给出可读提示。
     *
     * @param error   校验过程中抛出的异常（可含多层 cause）
     * @param content 被校验的配置原文，用于截取问题行
     */
    public static YamlIssue describe(Throwable error, String content) {
        MarkedYAMLException yamlError = find(error, MarkedYAMLException.class);
        if (yamlError != null) {
            Mark mark = yamlError.getProblemMark() != null ? yamlError.getProblemMark() : yamlError.getContextMark();
            int line = mark == null ? 0 : mark.getLine() + 1;
            int column = mark == null ? 0 : mark.getColumn() + 1;
            return new YamlIssue(line, column, hint(yamlError.getProblem()), snippet(content, line));
        }
        UnrecognizedPropertyException unknown = find(error, UnrecognizedPropertyException.class);
        if (unknown != null) {
            return new YamlIssue(0, 0, "未知字段 \"" + unknown.getPropertyName()
                + "\"：检查拼写，以及该字段是否因为缩进挂到了错误的父节点下（字段名用 kebab-case）", "");
        }
        return new YamlIssue(0, 0, message(error), "");
    }

    /** 一条完整的错误摘要，供校验结果列表使用。 */
    public static String summary(Throwable error, String content) {
        return describe(error, content).summary();
    }

    private static <T extends Throwable> T find(Throwable error, Class<T> type) {
        Throwable current = error;
        while (current != null && current.getCause() != current) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }

    private static String snippet(String content, int line) {
        if (content == null || line <= 0) {
            return "";
        }
        String[] lines = content.split("\n", -1);
        if (line > lines.length) {
            return "";
        }
        String raw = lines[line - 1].replace("\r", "");
        String trimmed = raw.strip();
        return trimmed.length() > SNIPPET_LIMIT ? trimmed.substring(0, SNIPPET_LIMIT) + "…" : trimmed;
    }

    /**
     * 按 SnakeYAML 的 problem 文本给出缩进方向的中文猜测。原文附在括号里，便于对照文档排查。
     */
    private static String hint(String problem) {
        String raw = problem == null ? "" : problem.strip();
        String lower = raw.toLowerCase(Locale.ROOT);
        String text;
        if (lower.contains("tab")) {
            text = "用了 Tab 缩进：YAML 只接受空格，请改成 2 个空格";
        } else if (lower.contains("mapping values are not allowed")) {
            text = "冒号位置不合法：多半是缩进层级错了，或值里的冒号没有加引号";
        } else if (lower.contains("could not find expected ':'")) {
            text = "缺少冒号：键后面需要 \": \"，或被缩进拆成了新块";
        } else if (lower.contains("expected <block end>")) {
            text = "缩进不齐：这一行的缩进与同层其他行不一致";
        } else if (lower.contains("block scalar") || lower.contains("a comment or a line break")) {
            text = "多行文本块（| 或 >）内容缩进不一致：块内每行都要比 | 所在行更深";
        } else if (lower.contains("expected a key") || lower.contains("did not find expected key")) {
            text = "没找到键：缩进可能多了一层，或上一行的值没写完";
        } else if (lower.contains("duplicate key")) {
            text = "同一层出现了重复键";
        } else if (lower.contains("unexpected end of stream") || lower.contains("end of stream")) {
            text = "文件提前结束：可能有未闭合的引号或方括号";
        } else {
            text = "YAML 语法错误";
        }
        return raw.isEmpty() ? text : text + "（原文：" + raw + "）";
    }

    private static String message(Throwable error) {
        String text = error.getMessage();
        return text == null || text.isBlank() ? "配置解析失败：" + error.getClass().getSimpleName() : text.strip();
    }
}
