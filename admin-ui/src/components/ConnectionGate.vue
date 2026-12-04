<script setup lang="ts">
import { ref } from 'vue';
import { getApiBase, resetApiBase, setApiBase, type ApiFailure } from '../api';
import { toast } from '../store';

/**
 * 连接设置：管理接口请求失败（404、跨域、打到了静态站点）时展示。
 *
 * 这里不猜「是不是令牌错了」—— 令牌问题只会是 401，404/网络错误一律先看地址。
 */
const props = defineProps<{ error: ApiFailure | null }>();
const emit = defineEmits<{ retry: [] }>();

const value = ref(getApiBase());

function save(): void {
  // 空串是合法值：表示接口就在同源根下
  setApiBase(value.value);
  toast('地址已保存，正在重试');
  emit('retry');
}

function restore(): void {
  resetApiBase();
  value.value = getApiBase();
  toast('已恢复自动推断');
  emit('retry');
}
</script>

<template>
  <div class="gate">
    <div class="gate-card wide">
      <h2>{{ props.error ? '连不上管理接口' : '连接设置' }}</h2>
      <p class="hint">
        当前请求前缀：<code>{{ getApiBase() || '（同源根）' }}</code>
      </p>
      <p v-if="props.error" class="hint error-line">
        {{ props.error.message }}<template v-if="props.error.url">：<code>{{ props.error.url }}</code></template>
      </p>
      <p class="hint">
        默认前缀是 <code>/__gateway</code>；改了 <code>gateway.admin-path</code> 或把前端独立部署到别的域名时，在这里填后端完整地址，
        例如 <code>http://10.0.0.8:3000/__gateway</code>。跨域时后端需在 <code>gateway.cors.allowed-origins</code> 放行本站。
      </p>
      <input
        v-model="value"
        type="text"
        autocomplete="off"
        spellcheck="false"
        placeholder="http://host:port/__gateway"
        @keyup.enter="save"
      >
      <div class="gate-actions">
        <button class="primary" type="button" @click="save">保存并重试</button>
        <button class="ghost" type="button" @click="restore">恢复自动推断</button>
      </div>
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
  .gate-card.wide { width: min(620px, 100%); }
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
  .gate-card .hint { margin: 0 0 8px; line-height: 1.7; }
  .error-line { color: #b91c1c; }
  .gate-actions { display: flex; gap: 8px; }
</style>
