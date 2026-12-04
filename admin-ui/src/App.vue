<script setup lang="ts">
import { onMounted, ref } from 'vue';
import AppHeader from './components/AppHeader.vue';
import ConnectionGate from './components/ConnectionGate.vue';
import TokenGate from './components/TokenGate.vue';
import ToastHost from './components/ToastHost.vue';
import { api, getToken, setToken, type ApiFailure } from './api';
import { banner, clearBanner, toast } from './store';

interface Health {
  status: string;
  endpointCount: number;
  routeCount: number;
  uptimeSeconds: number;
  loadedAt: string;
  /** 传输模块控制台地址，仅模块与控制台都开启时后端才返回 */
  transferConsoleUrl?: string;
}

interface Session {
  required: boolean;
  authenticated: boolean;
}

/**
 * loading：探测中；ok：可进入；token：明确要求令牌；unreachable：接口地址不通。
 *
 * 注意不要把「请求失败」也当成「需要令牌」：404 往往是 API 前缀不对，
 * 显示令牌输入框只会让人一直输令牌也进不去。
 */
type Phase = 'loading' | 'ok' | 'token' | 'unreachable';

const phase = ref<Phase>('loading');
const connectionError = ref<ApiFailure | null>(null);
const settingsOpen = ref(false);
const health = ref<Health | null>(null);

async function refreshHealth(): Promise<void> {
  try {
    const data = await api<Health>('/health');
    health.value = data && typeof data === 'object' ? data : null;
  } catch {
    health.value = null;
  }
}

async function start(): Promise<void> {
  phase.value = 'loading';
  settingsOpen.value = false;
  try {
    // /session 在管理认证过滤器里是放行的，用它判断「要不要登录」，避免先打一堆 401
    const session = await api<Session>('/session');
    connectionError.value = null;
    phase.value = session?.required && !session.authenticated && !getToken() ? 'token' : 'ok';
  } catch (error) {
    connectionError.value = error as ApiFailure;
    phase.value = 'unreachable';
  }
  await refreshHealth();
}

onMounted(start);

function onAuthenticated(): void {
  phase.value = 'ok';
  clearBanner();
  toast('令牌已保存');
  void refreshHealth();
}

async function logout(): Promise<void> {
  try {
    await api('/session', { method: 'DELETE' });
  } catch {
    /* 后端不可达时也要清本地令牌 */
  }
  setToken('');
  health.value = null;
  phase.value = 'token';
}
</script>

<template>
  <AppHeader
    :health="health"
    @request-token="phase = 'token'"
    @settings="settingsOpen = true"
    @refresh="refreshHealth"
    @logout="logout"
  />
  <main>
    <div v-if="banner" class="banner show" :class="banner.kind">
      <button type="button" class="banner-close" title="关闭" @click="clearBanner">×</button>
      {{ banner.text }}
    </div>
    <ConnectionGate
      v-if="phase === 'unreachable' || settingsOpen"
      :error="connectionError"
      @retry="start"
    />
    <TokenGate v-else-if="phase === 'token'" @authenticated="onAuthenticated" />
    <router-view v-else-if="phase === 'ok'" />
  </main>
  <ToastHost />
</template>

<style>
  /* 补充 admin.css 里没有的两个小样式：信息条变体与关闭按钮 */
  .banner.info { border-color: #bfdbfe; background: #eff6ff; color: #1e3a8a; }
  .banner-close {
    float: right;
    padding: 0 6px;
    border: 0;
    background: transparent;
    color: inherit;
    font-size: 16px;
    line-height: 1.2;
    cursor: pointer;
    opacity: .7;
  }
  .banner-close:hover { opacity: 1; }
</style>
