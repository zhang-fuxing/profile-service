import { ref } from 'vue';
import type { ApiFailure } from './api';

/** 顶部横幅：配置告警、请求错误、剪贴板不可用等需要长时间可见的信息。 */
export const banner = ref<{ kind: 'info' | 'error'; text: string } | null>(null);

/** 右下角短提示。 */
export const toastText = ref('');

let toastTimer: number | undefined;

export function showMessage(text: string): void {
  banner.value = { kind: 'info', text };
}

export function clearBanner(): void {
  banner.value = null;
}

export function showError(error: unknown): void {
  if (!error) {
    clearBanner();
    return;
  }
  const failure = error as ApiFailure;
  const data = (failure.data || {}) as any;
  let text = `请求失败（HTTP ${failure.status ?? '?'}）`;
  if (data.code) {
    text += ` · ${data.code}`;
  }
  if (data.message) {
    text += `\n${data.message}`;
  }
  if (failure.status === 401) {
    text += '\n登录已失效：请在右上角重新填写管理令牌（X-Admin-Token）。';
  }
  banner.value = { kind: 'error', text };
}

export function toast(message: string): void {
  toastText.value = message;
  window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => {
    toastText.value = '';
  }, 2600);
}

/**
 * 复制文本。
 *
 * navigator.clipboard 只在安全上下文（https / localhost）存在，内网 http + IP 部署时是 undefined，
 * 所以必须保留 execCommand('copy') 兜底，否则点了「复制」会毫无反应。
 */
export function copyText(text: string): Promise<void> {
  const value = String(text ?? '');
  return new Promise<void>((resolve, reject) => {
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(value).then(
        () => resolve(),
        () => (legacyCopy(value) ? resolve() : reject(new Error('copy-failed')))
      );
      return;
    }
    legacyCopy(value) ? resolve() : reject(new Error('copy-failed'));
  });
}

/** 兼容非安全上下文：借一个不可见的只读 textarea 选中后执行 copy 命令。 */
function legacyCopy(value: string): boolean {
  const area = document.createElement('textarea');
  area.value = value;
  area.setAttribute('readonly', 'readonly');
  area.style.position = 'fixed';
  area.style.top = '0';
  area.style.left = '-9999px';
  area.style.opacity = '0';
  document.body.appendChild(area);
  let copied = false;
  try {
    area.focus();
    area.select();
    area.setSelectionRange(0, value.length);
    copied = document.execCommand('copy');
  } catch {
    copied = false;
  } finally {
    document.body.removeChild(area);
  }
  return copied;
}
