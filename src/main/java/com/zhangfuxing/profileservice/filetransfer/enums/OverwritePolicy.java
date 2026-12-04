package com.zhangfuxing.profileservice.filetransfer.enums;

/**
 * 目标路径已存在文件时的处理策略。
 */
public enum OverwritePolicy {

    /** 自动改名追加序号，保留两个文件：a.txt -> a(1).txt */
    RENAME,

    /** 直接覆盖 */
    OVERWRITE,

    /** 跳过不覆盖，返回被跳过的结果 */
    SKIP,

    /** 直接报错，由调用方决定后续动作 */
    FAIL;

    public static OverwritePolicy parse(String value, OverwritePolicy defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        for (OverwritePolicy policy : values()) {
            if (policy.name().equalsIgnoreCase(value.trim())) {
                return policy;
            }
        }
        return defaultValue;
    }
}
