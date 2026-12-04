<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { api, apiText } from '../api';
import { formatTime } from '../lib/format';
import { clearBanner, copyText, showError, showMessage, toast } from '../store';

interface ParamDef { name: string; in: string; type: string; required: boolean }
interface EndpointItem {
  id: string;
  path: string;
  methods: string[];
  sourceFile?: string;
  responseType?: string;
  datasource?: string;
  params?: ParamDef[];
  scenarios?: string[];
  description?: string;
  tags?: string[];
  delayMs?: number;
  enabled?: boolean;
  runtimeEnabled?: boolean;
}
interface EndpointsPayload {
  endpointCount: number;
  routeCount: number;
  loadMillis: number;
  loadedAt: string;
  sources: string[];
  warnings?: string[];
  endpoints: EndpointItem[];
}
interface FaultPayload { errorRate: number; delayMs: number }

const endpoints = ref<EndpointItem[]>([]);
const meta = ref<Omit<EndpointsPayload, 'endpoints' | 'warnings'> | null>(null);
const filter = ref('');
const sourceFilter = ref('');
const expanded = ref<Record<string, boolean>>({});
const busy = ref(false);
const faultRate = ref(0);
const faultDelay = ref(0);

/** 数据源数量：接口失败时保持未知，页面显示 -，不影响主列表 */
const datasourceCount = ref<number | null>(null);

const datasourceTotal = computed(() => datasourceCount.value ?? '-');

const sources = computed(() => {
  const list = new Set<string>();
  endpoints.value.forEach((item) => { if (item.sourceFile) list.add(item.sourceFile); });
  return [...list].sort();
});

const visible = computed(() => {
  const keyword = filter.value.trim().toLowerCase();
  return endpoints.value.filter((item) => {
    if (sourceFilter.value && item.sourceFile !== sourceFilter.value) return false;
    if (!keyword) return true;
    const haystack = [
      item.id, item.path, item.description, item.responseType, item.sourceFile, item.datasource,
      (item.tags || []).join(' '), (item.methods || []).join(' ')
    ].join(' ').toLowerCase();
    return haystack.includes(keyword);
  });
});

async function load(): Promise<void> {
  busy.value = true;
  try {
    const data = await api<EndpointsPayload>('/endpoints');
    endpoints.value = data.endpoints || [];
    meta.value = data;
    // 数据源接口是后加的，老版本后端没有时不阻塞列表
    try {
      const pools = await api<{ datasourceCount?: number }>('/datasources');
      datasourceCount.value = pools.datasourceCount ?? 0;
    } catch {
      datasourceCount.value = null;
    }
    if (data.warnings?.length) {
      showMessage(`配置加载告警：\n${data.warnings.join('\n')}`);
    } else {
      clearBanner();
    }
  } catch (error) {
    showError(error);
  } finally {
    busy.value = false;
  }
}

async function reload(): Promise<void> {
  busy.value = true;
  try {
    const data = await api<{ endpointCount: number; costMillis: number }>('/reload', { method: 'POST' });
    toast(`配置已重载：${data.endpointCount} 个接口，耗时 ${data.costMillis} ms`);
    clearBanner();
    await load();
  } catch (error) {
    showError(error);
    toast('重载失败，继续使用旧配置');
  } finally {
    busy.value = false;
  }
}

/** OpenAPI 用新窗口展示：先取文本再转 blob，避免浏览器把 JSON 当下载。 */
async function openApi(): Promise<void> {
  try {
    const text = await apiText('/openapi.json');
    const url = URL.createObjectURL(new Blob([text], { type: 'application/json' }));
    window.open(url, '_blank');
  } catch (error) {
    showError(error);
  }
}

async function loadFault(): Promise<void> {
  try {
    const data = await api<FaultPayload>('/fault');
    faultRate.value = data.errorRate;
    faultDelay.value = data.delayMs;
  } catch {
    /* 未填令牌时不打扰用户 */
  }
}

async function applyFault(reset: boolean): Promise<void> {
  try {
    const query = reset
      ? '?reset=true'
      : `?error-rate=${encodeURIComponent(String(faultRate.value))}&delay-ms=${encodeURIComponent(String(faultDelay.value))}`;
    const data = await api<FaultPayload>(`/fault${query}`, { method: 'POST' });
    faultRate.value = data.errorRate;
    faultDelay.value = data.delayMs;
    clearBanner();
    toast(`故障注入：错误率 ${data.errorRate}，延迟 ${data.delayMs}ms`);
  } catch (error) {
    showError(error);
  }
}

async function toggleEndpoint(id: string, enabled: boolean): Promise<void> {
  try {
    await api(`/endpoints/${encodeURIComponent(id)}/enabled?enabled=${enabled}`, { method: 'POST' });
    toast(`${enabled ? '已启用：' : '已停用：'}${id}`);
    await load();
  } catch (error) {
    showError(error);
  }
}

async function clearState(): Promise<void> {
  if (!window.confirm('清空所有有状态 CRUD 的内存数据？')) return;
  try {
    await api('/state', { method: 'DELETE' });
    toast('内存数据已清空');
  } catch (error) {
    showError(error);
  }
}

async function copyPath(path: string): Promise<void> {
  const text = window.location.origin + path;
  try {
    await copyText(text);
    toast(`已复制：${text}`);
  } catch {
    showMessage(`浏览器不允许访问剪贴板，请手动选中复制：${text}`);
  }
}

function toggleRow(id: string): void {
  expanded.value = { ...expanded.value, [id]: !expanded.value[id] };
}

onMounted(() => {
  void load();
  void loadFault();
});
</script>

<template>
  <section class="cards">
    <div class="card"><div class="label">接口数</div><div class="value">{{ meta?.endpointCount ?? '-' }}</div></div>
    <div class="card"><div class="label">路由数</div><div class="value">{{ meta?.routeCount ?? '-' }}</div></div>
    <div class="card"><div class="label">加载耗时</div><div class="value">{{ meta ? `${meta.loadMillis} ms` : '-' }}</div></div>
    <div class="card"><div class="label">数据源</div><div class="value">{{ datasourceTotal }}</div></div>
    <div class="card"><div class="label">最近加载</div><div class="value small">{{ formatTime(meta?.loadedAt) }}</div></div>
    <div class="card"><div class="label">配置来源</div><div class="value small">{{ meta?.sources?.length ? meta.sources.join('、') : '-' }}</div></div>
  </section>

  <div class="toolbar">
    <input v-model="filter" type="search" placeholder="按路径、接口 id、标签、描述过滤…">
    <select v-model="sourceFilter" title="按来源文件过滤">
      <option value="">全部来源</option>
      <option v-for="source in sources" :key="source" :value="source">{{ source }}</option>
    </select>
    <button class="primary" type="button" :disabled="busy" @click="load">刷新列表</button>
    <button type="button" :disabled="busy" @click="reload">重新加载配置</button>
    <button type="button" @click="openApi">查看 OpenAPI</button>
    <span class="fault-box">
      故障注入
      <label>错误率 <input v-model.number="faultRate" type="number" min="0" max="1" step="0.05"></label>
      <label>延迟 <input v-model.number="faultDelay" type="number" min="0" step="100"> ms</label>
      <button type="button" @click="applyFault(false)">应用</button>
      <button type="button" @click="applyFault(true)">重置</button>
    </span>
    <button type="button" @click="clearState">清空内存数据</button>
  </div>
  <div class="hint" style="margin-bottom:10px">点击任意行可展开入参与场景详情；重载失败时服务继续使用旧配置。</div>

  <table>
    <thead>
      <tr>
        <th style="width:88px">方法</th>
        <th>路径</th>
        <th style="width:180px">接口 id</th>
        <th style="width:160px">来源文件</th>
        <th style="width:120px">数据源</th>
        <th style="width:80px">响应</th>
        <th style="width:70px">参数</th>
        <th style="width:70px">场景</th>
        <th>描述 / 标签</th>
        <th style="width:150px"></th>
      </tr>
    </thead>
    <tbody>
      <template v-for="item in visible" :key="item.id">
        <tr class="item" @click="toggleRow(item.id)">
          <td>
            <span
              v-for="method in (item.methods.length ? item.methods : ['*'])"
              :key="method"
              class="method"
              :class="method"
            >{{ method }}</span>
          </td>
          <td class="path">{{ item.path }}</td>
          <td class="mono">{{ item.id }}</td>
          <td class="mono">{{ item.sourceFile || '-' }}</td>
          <td>
            <span v-if="item.datasource" class="tag ds">{{ item.datasource }}</span>
            <span v-else class="muted">-</span>
          </td>
          <td>{{ item.responseType }}</td>
          <td>{{ item.params?.length || 0 }}</td>
          <td>{{ item.scenarios?.length || 0 }}</td>
          <td>
            {{ item.description || '-' }}
            <div v-if="item.tags?.length">
              <span v-for="tag in item.tags" :key="tag" class="tag">{{ tag }}</span>
            </div>
          </td>
          <td class="actions">
            <button
              type="button"
              @click.stop="toggleEndpoint(item.id, item.runtimeEnabled === false)"
            >{{ item.runtimeEnabled === false ? '启用' : '停用' }}</button>
            <button type="button" @click.stop="copyPath(item.path)">复制路径</button>
          </td>
        </tr>
        <tr v-if="expanded[item.id]" class="detail">
          <td colspan="10">
            <div class="detail-inner">
              <div>
                <h4>入参</h4>
                <div v-if="!item.params?.length" class="muted">无入参声明</div>
                <table v-else>
                  <thead><tr><th>名称</th><th>位置</th><th>类型</th><th>必填</th></tr></thead>
                  <tbody>
                    <tr v-for="param in item.params" :key="`${param.in}.${param.name}`">
                      <td class="mono">{{ param.name }}</td>
                      <td>{{ param.in }}</td>
                      <td>{{ param.type }}</td>
                      <td>{{ param.required ? '是' : '否' }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <div>
                <h4>场景</h4>
                <div v-if="!item.scenarios?.length" class="muted">无场景配置</div>
                <div v-else>
                  <span v-for="(name, index) in item.scenarios" :key="index" class="tag">{{ name || '未命名' }}</span>
                </div>
                <h4 style="margin-top:12px">其他</h4>
                <div class="hint">
                  响应类型：{{ item.responseType }} · 延迟：{{ item.delayMs || 0 }}ms ·
                  启用：{{ item.enabled === false ? '否' : '是' }}
                  <template v-if="item.datasource"> · 数据源：{{ item.datasource }}</template>
                </div>
              </div>
            </div>
          </td>
        </tr>
      </template>
    </tbody>
  </table>
  <div v-if="!visible.length" class="empty">没有匹配的接口</div>
</template>
