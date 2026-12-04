package com.zhangfuxing.profileservice.gateway.support;

/**
 * 配置文件校验问题的定位信息。{@code line}/{@code column} 从 1 开始，无法定位时为 0。
 */
public record YamlIssue(int line, int column, String hint, String snippet) {

    /**
     * 一行可读摘要：带行号时前置「第 N 行第 M 列」，便于日志与纯文本结果直接定位。
     */
    public String summary() {
        if (line > 0) {
            return "第 " + line + " 行" + (column > 0 ? "第 " + column + " 列" : "") + "：" + hint;
        }
        return hint;
    }
}
