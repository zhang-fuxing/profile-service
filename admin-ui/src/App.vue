<script setup lang="ts">
import { onMounted, ref } from 'vue';
import AppHeader from './components/AppHeader.vue';
import TokenGate from './components/TokenGate.vue';
import ToastHost from './components/ToastHost.vue';
import { api, setToken } from './api';
import { banner, clearBanner, toast } from './store';

interface Health {
  status: string;
  endpointCount: number;
  routeCount: number;
  uptimeSeconds: number;
  loadedAt: string;
}

const ready = ref(false);
const needToken = ref(false);
const health = ref<Health | null>(null);

async function refreshHealth(): Promise<void> {
  try {
    health.value = await api<Health>('/health');
  } catch {
    health.value = null;
  }
}

onMounted(async () => {
  try {
    // /session 在管理认证过滤器里是放行的，用它判断「要不要登录」，避免先打一堆 401
    const session = await api<{ required: boolean; authenticated: boolean }>('/session');
    needToken.value = session.required && !session.authenticated && !sessionStorage.getItem('gateway.adminToken');
  } catch {
    needToken.value = true;
  }
  ready.value = true;
  await refreshHealth();
});

function onAuthenticated(): void {
  needToken.value = false;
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
  needToken.value = true;
}
</script>

<template>
  <AppHeader
    :health="health"
    @request-token="needToken = true"
    @refresh="refreshHealth"
    @logout="logout"
  />
  <main>
    <div v-if="banner" class="banner show" :class="banner.kind">
      <button type="button" class="banner-close" title="关闭" @click="clearBanner">×</button>
      {{ banner.text }}
    </div>
    <TokenGate v-if="needToken" @authenticated="onAuthenticated" />
    <router-view v-else-if="ready" />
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
