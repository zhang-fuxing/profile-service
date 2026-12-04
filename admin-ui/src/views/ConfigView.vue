<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import { api, apiText } from '../api';
import { showError, toast } from '../store';
import { attach, type IndentIssue, type YamlEditorInstance } from '../lib/yaml-editor';

interface ConfigFile { name: string; path: string; writable: boolean; size: number; lastModified: string }
interface ValidationIssue { line: number; column: number; hint: string; snippet: string }
interface ValidationResult { valid: boolean; endpointCount: number; endpointIds: string[]; errors: string[]; issues?: ValidationIssue[] }
interface SaveResult { saved: boolean; endpointCount: number; loadMillis: number; warnings: string[]; message: string }
interface HistoryEntry { id: string; createdAt: string; size: number; sha256: string }

const files = ref<ConfigFile[]>([]);
const name = ref('');
const writable = ref(false);
const filePath = ref('');
const busy = ref(false);
const result = ref<{ kind: 'ok' | 'err'; lines: string[]; issues: ValidationIssue[] } | null>(null);

const history = ref<HistoryEntry[]>([]);
const historyId = ref('');
const historyContent = ref('');
const historyMeta = ref('保存或回滚前会自动备份当前版本，最多保留 100 份。');

const importFormat = ref('auto');
const importSource = ref('');
const importPreview = ref('');
const importMeta = ref('');
const importYaml = ref('');

const textareaRef = ref<HTMLTextAreaElement | null>(null);
const gutterRef = ref<HTMLElement | null>(null);
const statusRef = ref<HTMLElement | null>(null);
let editor: YamlEditorInstance | null = null;

const templateKey = ref('json');

/** 常用片段：字段名与 example.yml 一致，首行带 2 空格，插在 endpoints 列表里可直接用。 */
const TEMPLATES: Record<string, string> = {
  json: [
    '  - id: demo-json',
    '    path: /api/v1/demo',
    '    methods: [GET]',
    '    produces: [application/json]',
    '    description: 示例接口',
    '    tags: [demo]',
    '    request:',
    '      params:',
    '        - name: id',
    '          in: QUERY',
    '          required: true',
    '          type: STRING',
    '    response:',
    '      status: 200',
    '      type: json',
    '      json:',
    '        code: 0',
    '        message: ok',
    '        id: "${query.id}"'
  ].join('\n'),
  soap: [
    '  - id: demo-soap',
    '    path: /api/v1/demo/InterfaceBus.asmx',
    '    methods: [POST]',
    '    description: SOAP 信封入参，按元素名取值后返回 JSON',
    '    tags: [soap]',
    '    consumes: [text/xml, application/soap+xml]',
    '    produces: [application/json, text/xml]',
    '    request:',
    '      body-required: true',
    '      params:',
    '        - name: InterfaceCode',
    '          in: XML',
    '          required: true',
    '          status: 401',
    '          message: 缺失目标接口代码',
    '        - name: AccessAccount',
    '          in: XML',
    '    response:',
    '      status: 200',
    '      type: json',
    '      json:',
    '        Status: 1',
    "        Error: ''",
    '        Data:',
    '          function: "${params.InterfaceCode}"'
  ].join('\n'),
  proxy: [
    '  - id: demo-proxy',
    '    path: /api/v1/demo/proxy/**',
    '    methods: [GET, POST]',
    '    description: 透传到上游，base-url 可由请求头指定',
    '    tags: [proxy]',
    '    response:',
    '      type: proxy',
    '      proxy:',
    '        base-url: "${header.X-Upstream}"',
    '        timeout-ms: 3000',
    '        forward-headers: [X-Request-Id]'
  ].join('\n'),
  directory: [
    '  - id: demo-files',
    '    path: /api/v1/demo-files/**',
    '    methods: [GET, POST]',
    '    description: 目录共享，支持列表、下载、上传与新建目录',
    '    tags: [share]',
    '    response:',
    '      type: directory',
    '      directory:',
    '        path: ./shared',
    '        listing: true',
    '        download: true',
    '        upload: true',
    '        mkdir: true',
    '        max-upload-bytes: 10485760'
  ].join('\n')
};

const selectedFile = computed(() => files.value.find((item) => item.name === name.value) || null);

function showResult(kind: 'ok' | 'err', lines: string[], issues: ValidationIssue[] = []): void {
  result.value = { kind, lines: lines.filter(Boolean), issues };
}

function clearResult(): void {
  result.value = null;
}

/** 校验失败时把光标送到第一处可定位的问题行。 */
function focusFirst(issues?: ValidationIssue[]): void {
  const first = (issues || []).find((item) => item.line > 0);
  if (first) {
    editor?.reveal(first.line);
  }
}

function revealLine(line: number): void {
  editor?.reveal(line);
}

async function loadFiles(): Promise<void> {
  try {
    const data = await api<{ files: ConfigFile[] }>('/config-files');
    files.value = data.files || [];
    if (!name.value || !files.value.some((item) => item.name === name.value)) {
      name.value = files.value[0]?.name || '';
    }
    await loadFile();
  } catch (error) {
    showError(error);
  }
}

async function loadFile(): Promise<void> {
  if (!name.value) {
    writable.value = false;
    editor?.setValue('');
    return;
  }
  try {
    const data = await api<{ name: string; path: string; writable: boolean; content: string }>(
      `/config-files/${encodeURIComponent(name.value)}`
    );
    writable.value = !!data.writable;
    filePath.value = `${data.path}${data.writable ? ' · 可写' : ' · 只读'}`;
    editor?.setValue(data.content || '');
    clearResult();
    await loadHistory();
  } catch (error) {
    showError(error);
  }
}

async function validateRemote(): Promise<ValidationResult> {
  return api<ValidationResult>(`/config-files/${encodeURIComponent(name.value)}/validate`, {
    method: 'POST',
    headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
    body: editor?.getValue() || ''
  });
}

async function validate(): Promise<void> {
  if (!name.value) {
    toast('请先选择配置文件');
    return;
  }
  busy.value = true;
  try {
    const data = await validateRemote();
    if (data.valid) {
      showResult('ok', [
        `校验通过：${data.endpointCount} 个接口`,
        data.endpointIds?.length ? `接口 id：${data.endpointIds.join('、')}` : ''
      ]);
    } else {
      showResult('err', [`校验失败，共 ${(data.errors || []).length} 项：`, ...(data.errors || [])], data.issues);
      focusFirst(data.issues);
    }
  } catch (error) {
    showError(error);
  } finally {
    busy.value = false;
  }
}

async function save(): Promise<void> {
  if (!name.value) {
    toast('请先选择配置文件');
    return;
  }
  if (!writable.value) {
    toast('该配置文件只读，不能保存');
    return;
  }
  busy.value = true;
  try {
    const check = await validateRemote();
    if (!check.valid) {
      showResult('err', ['校验失败，已取消保存：', ...(check.errors || [])], check.issues);
      focusFirst(check.issues);
      return;
    }
    const saved = await api<SaveResult>(`/config-files/${encodeURIComponent(name.value)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'text/plain;charset=UTF-8' },
      body: editor?.getValue() || ''
    });
    showResult('ok', [
      `已保存并重载：${saved.endpointCount} 个接口，耗时 ${saved.loadMillis} ms`,
      ...(saved.warnings || []).map((warning) => `告警：${warning}`)
    ]);
    toast('配置已保存并重载');
    await loadHistory();
  } catch (error) {
    showError(error);
    showResult('err', [(error as any)?.data?.message || (error as Error).message]);
  } finally {
    busy.value = false;
  }
}

async function loadHistory(): Promise<void> {
  if (!name.value) {
    history.value = [];
    return;
  }
  try {
    const data = await api<{ history: HistoryEntry[] }>(
      `/config-files/${encodeURIComponent(name.value)}/history`
    );
    history.value = data.history || [];
    historyId.value = history.value[0]?.id || '';
    historyContent.value = '';
    historyMeta.value = history.value.length
      ? `共 ${history.value.length} 个版本，最新在前；回滚会先备份当前版本。`
      : '尚未产生历史版本；下一次保存或回滚会自动备份当前内容。';
  } catch (error) {
    history.value = [];
    showError(error);
  }
}

async function viewHistory(): Promise<void> {
  if (!name.value || !historyId.value) {
    toast('请先选择历史版本');
    return;
  }
  try {
    const data = await api<{ content: string; createdAt: string }>(
      `/config-files/${encodeURIComponent(name.value)}/history/${encodeURIComponent(historyId.value)}`
    );
    historyContent.value = data.content || '';
    historyMeta.value = `版本 ${historyId.value} · ${data.createdAt || ''}`;
  } catch (error) {
    showError(error);
  }
}

function loadHistoryIntoEditor(): void {
  if (!historyContent.value) {
    toast('请先点「查看」加载该版本内容');
    return;
  }
  editor?.setValue(historyContent.value);
  clearResult();
  toast('历史版本已载入编辑器，保存前请先校验');
}

async function rollback(): Promise<void> {
  if (!name.value || !historyId.value) {
    toast('请先选择历史版本');
    return;
  }
  if (!window.confirm(`回滚到 ${historyId.value}？\n当前编辑内容会被覆盖，当前文件会先自动备份。`)) {
    return;
  }
  busy.value = true;
  try {
    const saved = await api<SaveResult>(
      `/config-files/${encodeURIComponent(name.value)}/history/${encodeURIComponent(historyId.value)}/rollback`,
      { method: 'POST' }
    );
    await loadFile();
    showResult('ok', [
      `已回滚到 ${historyId.value} 并重载：${saved.endpointCount} 个接口，耗时 ${saved.loadMillis} ms`,
      ...(saved.warnings || []).map((warning) => `告警：${warning}`)
    ]);
    toast('配置已回滚并重载');
  } catch (error) {
    showError(error);
  } finally {
    busy.value = false;
  }
}

/** 在光标处插入片段；用 setRangeText 保留撤销栈。 */
function insertTemplate(): void {
  const textarea = textareaRef.value;
  const snippet = TEMPLATES[templateKey.value];
  if (!textarea || !snippet) return;
  const position = textarea.selectionStart;
  const lineStart = textarea.value.lastIndexOf('\n', position - 1) + 1;
  const atLineStart = textarea.value.slice(lineStart, position).trim() === '';
  const insert = `${atLineStart ? '' : '\n'}${snippet}\n`;
  textarea.setRangeText(insert, position, textarea.selectionEnd, 'end');
  editor?.refresh();
  textarea.focus();
  toast('已插入片段，请改掉 id 与 path 后再校验保存');
}

function fixTabs(): void {
  const changed = editor?.convertIndentTabs() || 0;
  toast(changed ? `已把 ${changed} 行的 Tab 缩进换成 2 个空格` : '没有发现缩进里的 Tab');
}

async function previewImport(): Promise<void> {
  if (!importSource.value.trim()) {
    toast('请先粘贴或选择要导入的 JSON');
    return;
  }
  busy.value = true;
  importYaml.value = '';
  importPreview.value = '';
  try {
    const data = await api<{ yaml: string; format: string; endpointCount: number; warnings?: string[] }>(
      `/import/preview?format=${encodeURIComponent(importFormat.value)}`,
      { method: 'POST', headers: { 'Content-Type': 'text/plain;charset=UTF-8' }, body: importSource.value }
    );
    importYaml.value = data.yaml || '';
    importPreview.value = importYaml.value;
    const lines = [`识别为 ${data.format}，生成 ${data.endpointCount} 个接口`];
    (data.warnings || []).forEach((warning) => lines.push(`提示：${warning}`));
    importMeta.value = lines.join(' · ');
  } catch (error) {
    showError(error);
    importMeta.value = (error as any)?.data?.message || (error as Error).message;
  } finally {
    busy.value = false;
  }
}

function loadImportIntoEditor(): void {
  if (!importYaml.value) {
    toast('请先解析预览');
    return;
  }
  if (editor?.getValue().trim() && !window.confirm('载入导入结果会覆盖当前编辑器内容，继续？')) {
    return;
  }
  editor?.setValue(importYaml.value);
  clearResult();
  toast('导入结果已载入编辑器，保存前请先校验');
}

/** 选择本地 JSON 文件读进导入框。 */
function onImportFile(event: Event): void {
  const file = (event.target as HTMLInputElement).files?.[0];
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    importSource.value = String(reader.result || '');
    importMeta.value = `已读取 ${file.name}，点击「解析预览」`;
  };
  reader.readAsText(file);
}

onMounted(async () => {
  await nextTick();
  if (textareaRef.value) {
    editor = attach(textareaRef.value, {
      gutter: gutterRef.value,
      status: statusRef.value,
      indent: 2,
      onSave: () => void save(),
      onNotice: (message) => toast(message)
    });
  }
  await loadFiles();
});

onBeforeUnmount(() => {
  editor?.dispose();
  editor = null;
});
</script>

<template>
  <div class="section-head">
    <h2>端点配置文件</h2>
    <select v-model="name" title="选择 gateway.endpoint-files 中的配置文件" @change="loadFile">
      <option v-if="!files.length" value="">未发现配置文件</option>
      <option v-for="file in files" :key="file.name" :value="file.name">
        {{ file.name }}{{ file.writable ? '' : '（只读）' }}
      </option>
    </select>
    <button type="button" @click="loadFiles">刷新文件</button>
    <button type="button" :disabled="busy || !name" @click="validate">校验内容</button>
    <button class="primary" type="button" :disabled="busy || !writable" @click="save">校验并保存</button>
    <span class="hint">{{ filePath }}</span>
  </div>
  <div class="hint" style="margin-bottom:10px">
    保存前会按「当前运行配置去掉该文件 + 编辑内容」整体校验，覆盖接口 id、路由冲突与占位符等规则；保存成功后自动重载，失败则回滚原文件。classpath 内资源只读。
  </div>

  <div class="editor-tools">
    <span class="hint">Tab / Shift+Tab 整块缩进 2 空格 · Enter 自动跟随缩进 · Ctrl+S 保存</span>
    <select v-model="templateKey" title="插入常用配置片段">
      <option value="json">JSON 端点</option>
      <option value="soap">SOAP 信封入参</option>
      <option value="proxy">代理透传</option>
      <option value="directory">目录共享</option>
    </select>
    <button type="button" @click="insertTemplate">插入片段</button>
    <button type="button" title="把行首缩进里的 Tab 换成 2 个空格" @click="fixTabs">Tab 转空格</button>
  </div>
  <div class="yaml-shell">
    <div ref="gutterRef" class="yaml-gutter" aria-hidden="true"></div>
    <textarea
      ref="textareaRef"
      class="config-editor yaml-input"
      spellcheck="false"
      wrap="off"
      placeholder="选择配置文件后加载内容…"
    ></textarea>
  </div>
  <div ref="statusRef" class="yaml-status ok"></div>

  <div v-if="result" class="config-result show" :class="result.kind">
    <div v-for="(line, index) in result.lines" :key="index">{{ line }}</div>
    <div v-if="result.issues.length" class="config-issue-list">
      <button
        v-for="issue in result.issues"
        :key="`${issue.line}-${issue.column}`"
        type="button"
        class="config-issue"
        @click="revealLine(issue.line)"
      >
        <span>第 {{ issue.line }} 行 · {{ issue.hint }}</span>
        <code v-if="issue.snippet">{{ issue.snippet }}</code>
      </button>
    </div>
  </div>

  <section class="history">
    <div class="section-head">
      <h3>历史版本</h3>
      <select v-model="historyId" title="选择历史版本" :disabled="!history.length">
        <option v-if="!history.length" value="">暂无历史</option>
        <option v-for="entry in history" :key="entry.id" :value="entry.id">
          {{ entry.createdAt }} · {{ entry.id }}
        </option>
      </select>
      <button type="button" :disabled="!historyId" @click="viewHistory">查看</button>
      <button type="button" :disabled="!historyContent" @click="loadHistoryIntoEditor">载入编辑器</button>
      <button class="primary" type="button" :disabled="busy || !historyId || !writable" @click="rollback">回滚</button>
    </div>
    <div class="hint">{{ historyMeta }}</div>
    <textarea v-if="historyContent" class="config-editor history-editor" readonly :value="historyContent"></textarea>
  </section>

  <section class="import-panel">
    <div class="section-head">
      <h3>导入接口</h3>
      <select v-model="importFormat" title="源格式">
        <option value="auto">自动识别</option>
        <option value="openapi">OpenAPI 3</option>
        <option value="postman">Postman 2.1</option>
        <option value="har">HAR</option>
      </select>
      <input type="file" accept=".json,.har,application/json" title="选择导出的 JSON 文件" @change="onImportFile">
      <button type="button" :disabled="busy" @click="previewImport">解析预览</button>
      <button class="primary" type="button" :disabled="!importYaml" @click="loadImportIntoEditor">载入编辑器</button>
    </div>
    <div class="hint" style="margin-bottom:8px">
      粘贴 OpenAPI / Postman Collection / HAR 的 JSON 内容，解析后生成 gateway endpoints YAML；载入编辑器会覆盖当前内容，保存前仍会整体校验。
    </div>
    <textarea
      v-model="importSource"
      class="config-editor import-source"
      spellcheck="false"
      placeholder="粘贴 OpenAPI / Postman / HAR JSON…"
    ></textarea>
    <div class="hint">{{ importMeta }}</div>
    <textarea v-if="importPreview" class="config-editor history-editor" readonly :value="importPreview"></textarea>
  </section>
</template>
