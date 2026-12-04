import { FileTransferClient, FileTransferError } from '@kingshine/file-transfer-sdk';

export { FileTransferError };
export type {
    TreeNode,
    ProgressInfo,
    QuotaSnapshot,
    UploadedFile,
    PageResult,
    FileRecordView,
    AuditLogView,
    ApiKeyView,
    ApiKeyCreated,
    UploadSessionView,
    SessionPage,
    SessionCleanupResult,
    OrphanItemView,
    OrphanScanResult,
    OrphanPurgeResult,
} from '@kingshine/file-transfer-sdk';

/**
 * 全应用唯一的 SDK 实例。
 *
 * <p>baseUrl 的决定方式：</p>
 * <ul>
 *   <li>开发期传空串：浏览器只同源访问 Vite dev server，{@code /api} 由代理补上
 *       {@code /transfer} 前缀再转给后端；</li>
 *   <li>打包后传 {@code /transfer}：页面挂在 {@code /transfer/} 下，
 *       而接口是 {@code /transfer/api/**}。SDK 自己拼 {@code /api/v1/...}，
 *       所以这里只需要给到前缀，不要写 {@code /transfer/api}。</li>
 * </ul>
 *
 * <p>直连 {@code http://host:8080} 会被 CORS 拦掉，而且票据 Cookie 也带不过去。</p>
 */
export const client = new FileTransferClient({
    baseUrl: import.meta.env.DEV ? '' : '/transfer',
    timeoutMs: 0,
});

/** 把 SDK 错误转成一句能直接给用户看的话 */
export function describeError(e: unknown): string {
    if (e instanceof FileTransferError) {
        return `${e.message}（${e.code}）`;
    }
    if (e instanceof DOMException && e.name === 'AbortError') {
        return '已取消';
    }
    if (e instanceof Error) {
        return e.message;
    }
    return String(e);
}
