<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { api, getToken, setToken } from '../api';
import { showError, toast } from '../store';

/**
 * 令牌入口：配置了 gateway.admin-token 且当前未认证时展示。
 * 令牌只写 sessionStorage，每个请求带 X-Admin-Token —— 这样独立部署（跨域）也能用，
 * 不依赖第三方 Cookie。
 */
const emit = defineEmits<{ authenticated: [] }>();

const value = ref('');
const busy = ref(false);

onMounted(() => {
  value.value = getToken();
});

async function submit(): Promise<void> {
  const token = value.value.trim();
  if (!token) {
    toast('请填写管理令牌');
    return;
  }
  busy.value = true;
  // 先落盘再验证：后续请求统一从 sessionStorage 取令牌
  setToken(token);
  try {
    await api('/session', { method: 'POST', headers: { 'X-Admin-Token': token } });
    emit('authenticated');
  } catch (error) {
    setToken('');
    showError(error);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="gate">
    <div class="gate-card">
      <h2>需要管理令牌</h2>
      <p class="hint">服务端配置了 <code>gateway.admin-token</code>，请填入令牌后再操作。</p>
      <input
        v-model="value"
        type="password"
        autocomplete="off"
        placeholder="X-Admin-Token"
        @keyup.enter="submit"
      >
      <button class="primary" type="button" :disabled="busy" @click="submit">
        {{ busy ? '验证中…' : '进入控制台' }}
      </button>
      <p class="hint">令牌只保存在本浏览器的 sessionStorage，不会写入 URL 或 Cookie。</p>
    </div>
  </div>
</template>

<style scoped>
  .gate { display: flex; justify-content: center; padding: 60px 0; }
  .gate-card {
    width: min(420px, 100%);
    padding: 24px;
    border: 1px solid var(--border);
    border-radius: 12px;
    background: var(--panel);
    box-shadow: 0 10px 30px rgba(15, 23, 42, .06);
  }
  .gate-card h2 { margin: 0 0 8px; font-size: 17px; }
  .gate-card input {
    width: 100%;
    margin: 12px 0;
    padding: 9px 12px;
    border: 1px solid var(--border);
    border-radius: 8px;
    font: inherit;
  }
  .gate-card code { padding: 1px 5px; border-radius: 4px; background: #f1f5f9; }
</style>
