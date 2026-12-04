/**
 * 管理 API 客户端：统一 API base、管理令牌注入与错误结构。
 *
 * base 的解析顺序：
 * 1. 入口页注入的 `window.__GATEWAY_ADMIN__.apiBase`（后端按真实 admin-path + context-path 写入）；
 * 2. 用户手动填过并保存到 localStorage 的地址（独立部署时用）；
 * 3. 按当前 URL 推断：`/__gateway/ui/` → `/__gateway`，`/ui/` → 同源根；
 * 4. 都推断不出时退回 `/__gateway`（默认 admin-path）。
 */

export interface ApiFailure extends Error {
  status?: number;
  data?: any;
  /** 实际请求的完整地址，排错时直接看这个。 */
  url?: string;
}

export interface RequestOptions {
  method?: string;
  headers?: Record<string, string>;
  body?: string;
}

const TOKEN_KEY = 'gateway.adminToken';
const BASE_KEY = 'gateway.apiBase';

/** 与后端 gateway.admin-path 的默认值一致。 */
export const DEFAULT_API_BASE = '/__gateway';

function normalize(base: string): string {
  const trimmed = String(base || '').trim().replace(/\/+$/, '');
  return trimmed;
}

function readStoredBase(): string {
  try {
    return localStorage.getItem(BASE_KEY) || '';
  } catch {
    return '';
  }
}

/** 从入口页拿到后端写的地址；空串是合法值（admin-path 为空、部署在根）。 */
function injectedBase(): string | null {
  const injected = (window as any).__GATEWAY_ADMIN__;
  return injected && typeof injected.apiBase === 'string' ? normalize(injected.apiBase) : null;
}

function inferBase(): string {
  const injected = injectedBase();
  if (injected !== null) return injected;
  const stored = normalize(readStoredBase());
  if (stored) return stored;
  const path = window.location.pathname;
  const index = path.lastIndexOf('/ui');
  if (index >= 0) return normalize(path.slice(0, index));
  return DEFAULT_API_BASE;
}

let currentBase = inferBase();

export function getApiBase(): string {
  return currentBase;
}

/** 手动指定后端地址（独立部署到静态服务器、或 admin-path 很特殊时用），立即生效。 */
export function setApiBase(value: string): void {
  currentBase = normalize(value);
  try {
    localStorage.setItem(BASE_KEY, currentBase);
  } catch {
    /* 隐私模式下不可写，忽略即可 */
  }
}

/** 清掉手动地址，回到自动推断。 */
export function resetApiBase(): void {
  try {
    localStorage.removeItem(BASE_KEY);
  } catch {
    /* 忽略 */
  }
  currentBase = inferBase();
}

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

function buildFailure(message: string, response: Response, url: string, data: any): ApiFailure {
  const error = new Error(message) as ApiFailure;
  error.status = response.status;
  error.url = url;
  error.data = data;
  return error;
}

export async function api<T = any>(path: string, options: RequestOptions = {}): Promise<T> {
  const url = getApiBase() + path;
  const response = await fetch(url, {
    method: options.method || 'GET',
    headers: authHeaders(options.headers),
    body: options.body,
    cache: 'no-store',
    // 同源时带上会话 Cookie；跨域时不发凭证，只靠 X-Admin-Token
    credentials: 'same-origin'
  });
  const text = await response.text();
  const contentType = response.headers.get('content-type') || '';
  let data: any = null;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = text;
    }
  }
  if (!response.ok) {
    throw buildFailure(`请求失败（HTTP ${response.status}）`, response, url, data);
  }
  // 打到了静态站点/前端路由时返回的是 index.html，这里明确报错，不要当成数据
  if (typeof data === 'string' && contentType.includes('text/html')) {
    throw buildFailure('返回的是 HTML 页面，管理接口地址可能不对', response, url, data.slice(0, 200));
  }
  return data as T;
}

/** 取原始文本（OpenAPI、回放 YAML 等），保留非 JSON 响应。 */
export async function apiText(path: string): Promise<string> {
  const url = getApiBase() + path;
  const response = await fetch(url, {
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
    throw buildFailure(`请求失败（HTTP ${response.status}）`, response, url, data);
  }
  return text;
}
