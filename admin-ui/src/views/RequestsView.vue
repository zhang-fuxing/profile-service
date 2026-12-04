<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { api } from '../api';
import { formatTime } from '../lib/format';
import { copyText, showError, showMessage, toast } from '../store';

interface RequestItem {
  id: number;
  at: string;
  method: string;
  path: string;
  query: string;
  status: number;
  durationMs: number;
  endpointId?: string;
  responsePreview?: string;
}

interface RequestDetail extends RequestItem {
  traceId: string;
  requestHeaders: Record<string, string>;
  requestBody?: string;
  responseContentType?: string;
  responseBody?: string;
  yaml: string;
}

interface ReplayResult {
  ok: boolean;
  message?: string;
  recordedStatus: number;
  status: number;
  durationMs: number;
  contentType?: string;
  body?: string;
  assertions?: { name: string; passed: boolean; expected: string; actual: string }[];
}

interface RecordingInfo {
  fullCapture: boolean;
  effectiveMaxBodyChars: number;
  persistEnabled: boolean;
  persistDir: string;
  archivedCount: number;
}

const requests = ref<RequestItem[]>([]);
const total = ref(0);
const keyword = ref('');
const detail = ref<RequestDetail | null>(null);
const replay = ref<ReplayResult | null>(null);
const replayError = ref('');
const recordingText = ref('');
const busy = ref(false);

/** 只保留时分秒，和旧页面一致。 */
function shortTime(value: string): string {
  return formatTime(value, false);
}

function detailText(item: RequestDetail): string {
  const headers = Object.keys(item.requestHeaders || {})
    .map((key) => `  ${key}: ${item.requestHeaders[key]}`)
    .join('\n');
  return `${item.method} ${item.path}${item.query ? `?${item.query}` : ''}\n`
    + `traceId: ${item.traceId}\n`
    + `命中接口: ${item.endpointId || '-'}\n`
    + `耗时: ${item.durationMs}ms\n\n`
    + `请求头:\n${headers || '  (无)'}\n\n`
    + `请求体:\n${item.requestBody || '(空)'}\n\n`
    + `响应 (${item.status}, ${item.responseContentType || '-'}):\n${item.responseBody || '(空)'}\n\n`
    + `---- 回放配置 ----\n${item.yaml}`;
}

async function load(): Promise<void> {
  try {
    const query = `?limit=30${keyword.value ? `&q=${encodeURIComponent(keyword.value)}` : ''}`;
    const data = await api<{ items: RequestItem[]; total: number }>(`/requests${query}`);
    requests.value = data.items || [];
    total.value = data.total || 0;
    void loadRecording();
  } catch (error) {
    showError(error);
  }
}

async function loadRecording(): Promise<void> {
  try {
    const info = await api<RecordingInfo>('/recording');
    const capture = info.fullCapture ? '完整录制'
      : (info.effectiveMaxBodyChars > 0 ? `body 截断 ${info.effectiveMaxBodyChars} 字符` : '完整录制');
    const persist = info.persistEnabled
      ? `落盘 ${info.persistDir}（已写 ${info.archivedCount} 条）`
      : '不落盘';
    recordingText.value = `${capture} · ${persist}`;
  } catch {
    recordingText.value = '';
  }
}

async function select(item: RequestItem): Promise<void> {
  try {
    detail.value = await api<RequestDetail>(`/requests/${item.id}`);
    replay.value = null;
    replayError.value = '';
  } catch (error) {
    showError(error);
  }
}

async function clearAll(): Promise<void> {
  busy.value = true;
  try {
    await api('/requests', { method: 'DELETE' });
    detail.value = null;
    replay.value = null;
    await load();
    toast('请求记录已清空');
  } catch (error) {
    showError(error);
  } finally {
    busy.value = false;
  }
}

async function copyYaml(): Promise<void> {
  if (!detail.value?.yaml) return;
  try {
    await copyText(detail.value.yaml);
    toast('回放配置已复制到剪贴板');
  } catch {
    showMessage('浏览器不允许访问剪贴板，请手动选中复制回放配置');
  }
}

async function replaySelected(): Promise<void> {
  if (!detail.value) {
    toast('请先选择一条请求');
    return;
  }
  busy.value = true;
  replayError.value = '';
  try {
    replay.value = await api<ReplayResult>(`/requests/${encodeURIComponent(detail.value.id)}/replay`, {
      method: 'POST'
    });
    toast(replay.value.ok ? '重放通过' : '重放未通过');
  } catch (error) {
    replay.value = null;
    replayError.value = (error as any)?.data?.message || (error as Error).message;
    showError(error);
  } finally {
    busy.value = false;
  }
}

onMounted(load);
</script>

<template>
  <div class="toolbar">
    <input v-model="keyword" type="search" placeholder="按路径、接口 id、traceId 搜索…" @input="load">
    <button class="primary" type="button" :disabled="busy" @click="load">刷新</button>
    <button type="button" :disabled="busy" @click="clearAll">清空记录</button>
    <button type="button" :disabled="!detail" @click="copyYaml">复制回放配置</button>
    <button type="button" :disabled="!detail || busy" @click="replaySelected">一键重放</button>
  </div>
  <div class="hint" style="margin-bottom:10px">
    共 {{ total }} 条，显示 {{ requests.length }} 条。{{ recordingText }}
  </div>

  <table>
    <thead>
      <tr>
        <th style="width:72px">时间</th>
        <th style="width:78px">方法</th>
        <th>路径</th>
        <th style="width:80px">状态</th>
        <th style="width:80px">耗时</th>
        <th style="width:180px">命中接口</th>
        <th>响应摘要</th>
      </tr>
    </thead>
    <tbody>
      <tr
        v-for="item in requests"
        :key="item.id"
        class="item"
        :class="{ selected: detail?.id === item.id }"
        @click="select(item)"
      >
        <td class="muted">{{ shortTime(item.at) }}</td>
        <td><span class="method" :class="item.method">{{ item.method }}</span></td>
        <td class="path">
          {{ item.path }}<span v-if="item.query" class="muted">?{{ item.query }}</span>
        </td>
        <td>{{ item.status }}</td>
        <td>{{ item.durationMs }} ms</td>
        <td class="mono">{{ item.endpointId || '-' }}</td>
        <td class="muted">{{ (item.responsePreview || '').slice(0, 60) }}</td>
      </tr>
    </tbody>
  </table>
  <div v-if="!requests.length" class="empty">暂无请求记录</div>

  <template v-if="detail">
    <h3 style="margin:20px 0 8px; font-size:15px">请求详情</h3>
    <pre class="detail-pre">{{ detailText(detail) }}</pre>
  </template>

  <div v-if="replay" class="config-result show" :class="replay.ok ? 'ok' : 'err'">
    重放{{ replay.ok ? '通过' : '失败' }}：{{ replay.message || '' }}
    原始状态 {{ replay.recordedStatus }} → 实际 {{ replay.status }}，耗时 {{ replay.durationMs }} ms，
    Content-Type: {{ replay.contentType || '-' }}
    <div v-for="item in replay.assertions || []" :key="item.name">
      {{ item.passed ? 'PASS' : 'FAIL' }} {{ item.name }} · 期望 {{ item.expected }} · 实际 {{ item.actual }}
    </div>
    <div v-if="replay.body">响应体：{{ String(replay.body).slice(0, 500) }}</div>
  </div>
  <div v-if="replayError" class="config-result show err">{{ replayError }}</div>
</template>

<style scoped>
  tr.item.selected { background: #eff6ff; }
  .detail-pre {
    margin: 0;
    padding: 14px 16px;
    border: 1px solid var(--border);
    border-radius: 10px;
    background: var(--panel);
    white-space: pre-wrap;
    word-break: break-all;
    font: 12px/1.6 ui-monospace, Consolas, "Cascadia Mono", monospace;
    max-height: 420px;
    overflow: auto;
  }
</style>
