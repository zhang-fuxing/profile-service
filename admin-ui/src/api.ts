/**
 * 管理 API 客户端：统一 API base、管理令牌注入与错误结构。
 *
 * base 的解析顺序：
 * 1. 运行时注入 `window.__GATEWAY_ADMIN__.apiBase`（独立部署时由 dist/config.js 提供）；
 * 2. 否则按当前 URL 推断：`/__gateway/ui/` → `/__gateway`，`admin-path` 改名后也能自动跟上；
 * 3. 都推断不出时用同源根路径。
 */

export interface ApiFailure extends Error {
  status?: number;
  data?: any;
}

export interface RequestOptions {
  method?: string;
  headers?: Record<string, string>;
  body?: string;
}

const TOKEN_KEY = 'gateway.adminToken';

function resolveApiBase(): string {
  const injected = (window as any).__GATEWAY_ADMIN__?.apiBase;
  if (typeof injected === 'string' && injected.trim()) {
    return injected.trim().replace(/\/+$/, '');
  }
  const path = window.location.pathname;
  const index = path.indexOf('/ui');
  return index > 0 ? path.slice(0, index) : '';
}

export const apiBase = resolveApiBase();

export function getToken(): string {
  try {
    return sessionStorage.getItem(TOKEN_KEY) || '';
  } catch {
    return '';
  }
}

export function setToken(token: string): void {
  const value = token.trim();
  try {
    if (value) {
      sessionStorage.setItem(TOKEN_KEY, value);
    } else {
      sessionStorage.removeItem(TOKEN_KEY);
    }
  } catch {
    /* 隐私模式下 sessionStorage 可能不可写，忽略即可 */
  }
}

/** 在给定请求头基础上补上管理令牌。 */
export function authHeaders(extra: Record<string, string> = {}): Record<string, string> {
  const token = getToken();
  return token ? { ...extra, 'X-Admin-Token': token } : { ...extra };
}

export async function api<T = any>(path: string, options: RequestOptions = {}): Promise<T> {
  const response = await fetch(apiBase + path, {
    method: options.method || 'GET',
    headers: authHeaders(options.headers),
    body: options.body,
    cache: 'no-store',
    // 同源时带上会话 Cookie（兼容旧登录方式）；跨域时不发凭证，只靠 X-Admin-Token
    credentials: 'same-origin'
  });
  const text = await response.text();
  let data: any = null;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = text;
    }
  }
  if (!response.ok) {
    const error = new Error(`HTTP ${response.status}`) as ApiFailure;
    error.status = response.status;
    error.data = data;
    throw error;
  }
  return data as T;
}

/** 取原始文本（OpenAPI、回放 YAML 等），保留非 JSON 响应。 */
export async function apiText(path: string): Promise<string> {
  const response = await fetch(apiBase + path, {
    headers: authHeaders(),
    cache: 'no-store',
    credentials: 'same-origin'
  });
  const text = await response.text();
  if (!response.ok) {
    let data: any = null;
    try {
      data = JSON.parse(text);
    } catch {
      /* 非 JSON 错误体 */
    }
    const error = new Error(`HTTP ${response.status}`) as ApiFailure;
    error.status = response.status;
    error.data = data;
    throw error;
  }
  return text;
}
