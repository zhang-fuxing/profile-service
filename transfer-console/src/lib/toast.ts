import { message } from 'ant-design-vue';

export type ToastKind = 'ok' | 'err' | 'info';

/**
 * 轻量提示：走 Ant Design Vue 的 message。
 *
 * <p>保留原来 toast(kind, text) 的签名，store 层（browse / queue / session）
 * 一行都不用改；只是把「自己画堆叠层」换成组件库的全局提示。</p>
 *
 * @param kind ok / err / info，对应 success / error / info 三种样式
 * @param text 提示正文
 * @param ms   停留毫秒数，默认 3.6 秒（message 的 duration 单位是秒）
 */
export function toast(kind: ToastKind, text: string, ms = 3600): void {
    const duration = Math.max(1, Math.round(ms / 1000));
    const opts = { content: text, duration };
    if (kind === 'ok') {
        message.success(opts);
    } else if (kind === 'err') {
        message.error(opts);
    } else {
        message.info(opts);
    }
}
