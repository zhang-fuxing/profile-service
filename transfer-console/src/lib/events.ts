/**
 * 跨组件的小事件约定。
 *
 * <p>控制台侧栏的配额条画在 {@code AppShell} 里，数据只在挂载时取一次；
 * 而「清理失效记录」发生在 {@code RecordsView}，两个组件没有父子关系，
 * 中间还隔着一层动态组件切换。为此单独引一套全局状态并不划算，
 * 用一个自定义事件单向通知即可：谁动了配额账本，谁喊一声，侧栏自己重新拉。</p>
 *
 * <p>事件名带 {@code ft:} 前缀，避免和浏览器原生事件、第三方库的事件重名。</p>
 */

/** 配额账本可能已经变化的通知事件名 */
export const QUOTA_CHANGED = 'ft:quota-changed';

/**
 * 通知侧栏的配额条重新拉取一次。
 *
 * <p>只管发信号、不做去重：调用方刚刚改过账本，多拉一次的成本可以忽略。</p>
 */
export function notifyQuotaChanged(): void {
    window.dispatchEvent(new Event(QUOTA_CHANGED));
}
