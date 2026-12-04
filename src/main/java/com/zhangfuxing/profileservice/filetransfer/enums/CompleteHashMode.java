package com.zhangfuxing.profileservice.filetransfer.enums;

/**
 * 分片 complete 时是否补算整文件哈希——针对「客户端没传 {@code sha256}」的情况。
 *
 * <p>背景：分片路径只有在 {@code complete?sha256=} 时才会读盘算一遍哈希并把记录标成
 * 「已校验」。不传的时候记录哈希为空，内容没被服务端确认过，因此不能当秒传源。
 * 补齐它有代价——整文件读一遍盘，几个 TB 的文件要几分钟，所以做成三档，
 * 而不是一刀切「一律算」或「一律不算」：</p>
 *
 * <ul>
 *   <li>{@link #OFF}：不补算。落盘最快，代价是这个文件永远不会被自动判定为可信，
 *       只能用管理端重算（{@code POST /admin/records/{fileId}/verify}）；</li>
 *   <li>{@link #ASYNC}：落盘后丢给后台线程补算，{@code complete} 立刻返回。
 *       记录会在一段时间后变成「已校验」，期间秒传可能 miss——对「传完就算完」的批量场景最合适；</li>
 *   <li>{@link #SYNC}：在 {@code complete} 返回前算完，返回的记录当场就带可信哈希。
 *       代价是这次请求要多读一遍盘，适合「传完马上就要给别人秒传」的小文件。</li>
 * </ul>
 *
 * <p>三档都还会再看体积上限 {@code hash-on-complete-max-size}：
 * 超过上限的文件直接跳过，不管哪一档——几百 GB 读一遍盘不是「顺便算一下」的量级。</p>
 */
public enum CompleteHashMode {

    OFF,
    ASYNC,
    SYNC;

    /**
     * 宽松解析：写错、留空一律按 {@link #ASYNC} 处理。
     *
     * <p>默认取 ASYNC 而不是 OFF：不阻塞上传，又能让绝大多数文件最终具备秒传资格。</p>
     */
    public static CompleteHashMode parse(String value) {
        if (value == null || value.isBlank()) {
            return ASYNC;
        }
        return switch (value.trim().toLowerCase()) {
            case "off", "none", "false" -> OFF;
            case "sync", "blocking", "inline" -> SYNC;
            default -> ASYNC;
        };
    }
}
