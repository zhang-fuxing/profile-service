package com.zhangfuxing.profileservice.filetransfer.enums;

/**
 * 分片 CRC32 校验策略。
 *
 * <p>三档不是"三种速度"，而是三种信任程度：</p>
 * <ul>
 *   <li>{@link #OFF}：完全不信客户端，也不校验——兼容存量调用方，代价是坏片发现不了；</li>
 *   <li>{@link #WARN}：有头就校验，不一致只记日志与审计，仍接受——默认值，先观察再收紧；</li>
 *   <li>{@link #ENFORCE}：缺头直接拒，不一致也拒——真正的完整性保障。</li>
 * </ul>
 */
public enum ChunkCrcMode {

    OFF,
    WARN,
    ENFORCE;

    /**
     * 宽松解析：写错、留空一律按 WARN 处理。
     *
     * <p>宁可多校验也不能因为一个拼写错误让整个服务起不来——但会在日志里提示。</p>
     */
    public static ChunkCrcMode parse(String value) {
        if (value == null || value.isBlank()) {
            return WARN;
        }
        return switch (value.trim().toLowerCase()) {
            case "off", "none", "false" -> OFF;
            case "enforce", "strict", "true" -> ENFORCE;
            default -> WARN;
        };
    }
}
