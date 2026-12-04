package com.zhangfuxing.profileservice;

import com.zhangfuxing.profileservice.gateway.support.YamlErrors;
import com.zhangfuxing.profileservice.gateway.support.YamlIssue;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * YAML 语法错误定位测试：保证管理台能拿到「第几行」与中文提示。
 */
class YamlErrorsTest {

    /** Tab 缩进：SnakeYAML 会精确指向 Tab 所在行，是用户最常踩的坑。 */
    @Test
    void tabIndentationReportsExactLine() {
        String content = "endpoints:\n  - id: tabbed\n\tpath: /tab\n";
        YamlIssue issue = describe(content);
        assertEquals(3, issue.line());
        assertEquals(1, issue.column());
        assertTrue(issue.hint().contains("Tab"), issue.hint());
        assertEquals("path: /tab", issue.snippet());
    }

    /** 缩进少一格：报错行必须落在文件范围内，且给出中文提示与原文片段。 */
    @Test
    void misalignedIndentationReportsChineseHintWithLine() {
        String content = "endpoints:\n"
                + "  - id: broken\n"
                + "    path: /broken\n"
                + "   response:\n"
                + "      type: json\n";
        YamlIssue issue = describe(content);
        assertTrue(issue.line() >= 1 && issue.line() <= 5, "行号应在 1-5 之间，实际 " + issue.line());
        assertTrue(issue.summary().startsWith("第 " + issue.line() + " 行"), issue.summary());
        assertTrue(issue.hint().matches("(?s).*[\\u4e00-\\u9fa5].*"), "提示应为中文：" + issue.hint());
        assertFalse(issue.snippet().isBlank());
    }

    private YamlIssue describe(String content) {
        try {
            new Yaml(new SafeConstructor(new LoaderOptions())).load(content);
            fail("期望 YAML 解析失败");
        } catch (RuntimeException ex) {
            return YamlErrors.describe(ex, content);
        }
        throw new IllegalStateException("unreachable");
    }
}
