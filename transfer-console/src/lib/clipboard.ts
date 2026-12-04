import { toast } from '@/lib/toast';

/**
 * 复制文本到剪贴板。
 *
 * <p>两级降级，因为两种失败原因不一样：</p>
 * <ol>
 *   <li>`navigator.clipboard` 只在安全上下文（https / localhost）可用，而且可能被浏览器权限拒掉；</li>
 *   <li>老办法 `execCommand('copy')` 已被标记废弃，但只要 textarea 真的拿到焦点就还能用。</li>
 * </ol>
 *
 * <p>焦点那一步是关键：不 focus 就直接 select，在部分环境下选区是空的，复制出来也是空串。</p>
 *
 * @param text   要复制的文本
 * @param okHint 成功提示的正文
 * @returns 是否成功（失败时已经弹过 toast，调用方不用再提示）
 */
export async function copyText(text: string, okHint = '已复制'): Promise<boolean> {
    try {
        await navigator.clipboard.writeText(text);
        toast('ok', okHint);
        return true;
    } catch {
        // 继续走兜底
    }
    const ta = document.createElement('textarea');
    ta.value = text;
    // 固定定位 + 透明，避免复制瞬间页面跳动
    ta.style.position = 'fixed';
    ta.style.top = '0';
    ta.style.left = '0';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    ta.setSelectionRange(0, ta.value.length);
    let ok = false;
    try {
        ok = document.execCommand('copy');
    } catch {
        ok = false;
    }
    ta.remove();
    toast(ok ? 'ok' : 'err', ok ? okHint : '复制失败，请手动选中文本');
    return ok;
}
