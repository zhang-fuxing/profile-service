<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { client, describeError } from '@/lib/sdk';
import { bytes, percent, speed, statusText } from '@/lib/format';
import { queue, totals } from '@/stores/queue';

/**
 * 服务端 /admin/transfers 的一行，字段名跟后端保持一致：
 * bytes 是已传字节（服务端没有 total，只统计流过的量），path 是目标相对路径。
 */
interface LiveTransfer {
    id?: string;
    kind?: string;
    uploadId?: string;
    path?: string;
    ip?: string;
    principal?: string;
    bytes?: number;
    speedBps?: number;
    running?: boolean;
    idleSeconds?: number;
    startedAt?: string;
}

interface LiveSnapshot {
    generatedAt: string;
    activeCount: number;
    taskCount: number;
    idleCount: number;
    totalSpeedBps: number;
    totalBytes: number;
    transfers: LiveTransfer[];
}

/** 超过这么多秒没有新字节，就当这次传输已结束，不再占着列表 */
const SHOW_IDLE_SECONDS = 2;
/** 这个窗口内还算「在传」，速率可信；再久速率按 0 看 */
const SPEED_IDLE_SECONDS = 1;
/** 采样间隔：比后端 1 秒的速率采样略快，避免「下面完成了上面还没动」 */
const POLL_MS = 800;

const live = ref<LiveSnapshot | null>(null);
const error = ref('');
const sum = ref(totals());
let timer = 0;

const serverColumns = [
    { title: '类型', key: 'kind', width: 90 },
    { title: '主体 / IP', key: 'who', dataIndex: 'principal', ellipsis: true },
    { title: '目标', key: 'path', dataIndex: 'path', ellipsis: true },
    { title: '已传', key: 'bytes', width: 120, align: 'right' as const },
    { title: '速率', key: 'speed', width: 130, align: 'right' as const },
    { title: '状态', key: 'state', width: 140 },
];

const localColumns = [
    { title: '文件', key: 'relPath', dataIndex: 'relPath', ellipsis: true },
    { title: '进度', key: 'progress', width: 220 },
    { title: '大小', key: 'size', width: 110, align: 'right' as const },
    { title: '速度', key: 'speed', width: 120, align: 'right' as const },
    { title: '状态', key: 'status', width: 160 },
];

const rows = computed(() =>
    (live.value?.transfers || [])
        .filter((t) => (t.idleSeconds ?? 0) <= SHOW_IDLE_SECONDS)
        // 正在传的排前面，其余按已传字节倒序
        .sort((a, b) => Number(b.running) - Number(a.running) || (b.bytes || 0) - (a.bytes || 0)),
);

/** 服务端的 kind 是大写枚举，兼容一下大小写，免得以后改小写就判错 */
function isDownload(record: Record<string, unknown>): boolean {
    return String(record.kind || '').toUpperCase() === 'DOWNLOAD';
}

/**
 * 速率只统计「最近还有字节」的条目。
 *
 * <p>后端的 totalSpeedBps 把刚结束、还没被摘掉的条目也算进去，
 * 于是会出现「在途 0 个、总速率 25MB/s」这种自相矛盾的组合。</p>
 */
const liveSpeed = computed(() =>
    rows.value
        .filter((t) => (t.idleSeconds ?? 0) <= SPEED_IDLE_SECONDS)
        .reduce((acc, t) => acc + Math.max(0, t.speedBps || 0), 0),
);

async function load(): Promise<void> {
    try {
        live.value = (await client.adminTransfers()) as LiveSnapshot;
        error.value = '';
    } catch (e) {
        error.value = describeError(e);
    }
    sum.value = totals();
}

/**
 * 状态判定跟速率用同一个窗口。
 *
 * <p>后端的 running 只表示「这一刻有没有分片请求」，分片之间是 false，
 * 直接拿来显示会让状态每几百毫秒在「传输中 / 空闲」之间闪。
 * 2 秒内还有字节就一律当传输中，更贴近人的感受。</p>
 */
function stateText(t: LiveTransfer): string {
    return (t.idleSeconds ?? 0) <= SPEED_IDLE_SECONDS ? '传输中' : '已结束';
}

function stateColor(t: LiveTransfer): string {
    return (t.idleSeconds ?? 0) <= SPEED_IDLE_SECONDS ? 'processing' : 'default';
}

function localColor(status: string): string {
    if (status === 'done') {
        return 'success';
    }
    if (status === 'error') {
        return 'error';
    }
    if (status === 'uploading') {
        return 'processing';
    }
    return 'default';
}

onMounted(async () => {
    await load();
    timer = window.setInterval(() => {
        void load();
    }, POLL_MS);
});

onUnmounted(() => {
    window.clearInterval(timer);
});

// 本地队列一结束就立刻再采一次，别让「下面已完成、上面还在跑」多挂两秒
watch(
    () => queue.running,
    (now, before) => {
        if (before && !now) {
            void load();
        }
    },
);
</script>

<template>
    <div class="page">
        <div class="page-head">
            <h2>传输</h2>
            <span v-if="live && !error" class="hint">每 {{ POLL_MS / 1000 }} 秒采样 · {{ live.generatedAt }}</span>
            <span class="page-spacer"></span>
            <a-button size="small" @click="load()">立即刷新</a-button>
        </div>

        <a-alert
            v-if="error"
            type="warning"
            show-icon
            :message="error"
            description="实时面板需要管理员 Key，普通 Key 只能看下面的本地队列。"
            class="block-gap"
        />

        <a-row :gutter="[12, 12]" class="block-gap">
            <a-col :xs="24" :sm="8">
                <a-card size="small">
                    <a-statistic title="服务端在途任务" :value="live ? rows.length : '-'">
                        <template #suffix>
                            <span class="stat-suffix">个</span>
                        </template>
                    </a-statistic>
                    <div class="stat-note">
                        <template v-if="live && live.taskCount > rows.length">
                            共登记 {{ live.taskCount }} 个，其余已结束待回收
                        </template>
                        <template v-else-if="live">按上传会话计，一个文件只算一个</template>
                        <template v-else>读取中</template>
                    </div>
                </a-card>
            </a-col>
            <a-col :xs="24" :sm="8">
                <a-card size="small">
                    <a-statistic title="当前总速率" :value="live ? speed(liveSpeed) : '—'" />
                    <div class="stat-note">只算最近 2 秒还有数据的任务</div>
                </a-card>
            </a-col>
            <a-col :xs="24" :sm="8">
                <a-card size="small">
                    <a-statistic title="本次已传" :value="bytes(sum.uploaded)" />
                    <div class="stat-note">
                        共 {{ bytes(sum.bytes) }} · 完成 {{ sum.done }} · 失败 {{ sum.failed }}
                    </div>
                    <div class="stat-note">按分片确认，比服务端字节数略滞后一片</div>
                </a-card>
            </a-col>
        </a-row>

        <a-card size="small" title="服务端任务" class="block-gap">
            <a-table
                :columns="serverColumns"
                :data-source="rows"
                :pagination="false"
                :locale="{ emptyText: '服务端此刻没有进行中的传输' }"
                row-key="id"
                size="small"
            >
                <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'kind'">
                        <!-- 服务端给的 kind 是大写枚举：UPLOAD / DOWNLOAD -->
                        <a-tag :color="isDownload(record) ? 'green' : 'blue'">
                            {{ isDownload(record) ? '下载' : '上传' }}
                        </a-tag>
                    </template>
                    <template v-else-if="column.key === 'who'">
                        <span :title="record.principal || ''">{{ record.principal || record.ip || '—' }}</span>
                    </template>
                    <template v-else-if="column.key === 'path'">
                        <span :title="record.path || ''">{{ record.path || '—' }}</span>
                    </template>
                    <template v-else-if="column.key === 'bytes'">
                        {{ bytes(record.bytes) }}
                    </template>
                    <template v-else-if="column.key === 'speed'">
                        {{ (record.idleSeconds ?? 0) <= SPEED_IDLE_SECONDS ? speed(record.speedBps) : '—' }}
                    </template>
                    <template v-else-if="column.key === 'state'">
                        <a-tag :color="stateColor(record)">{{ stateText(record) }}</a-tag>
                    </template>
                </template>
            </a-table>
        </a-card>

        <a-card size="small" title="本地队列">
            <template #extra>
                <span class="hint">{{ queue.items.length }} 个文件</span>
            </template>
            <a-table
                :columns="localColumns"
                :data-source="queue.items"
                :pagination="false"
                :locale="{ emptyText: '还没加入过文件' }"
                row-key="id"
                size="small"
            >
                <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'relPath'">
                        <span :title="record.relPath">{{ record.relPath }}</span>
                    </template>
                    <template v-else-if="column.key === 'progress'">
                        <a-progress
                            :percent="percent(record.uploaded, record.size)"
                            size="small"
                            :status="record.status === 'error' ? 'exception' : record.status === 'done' ? 'success' : 'normal'"
                        />
                    </template>
                    <template v-else-if="column.key === 'size'">
                        {{ bytes(record.size) }}
                    </template>
                    <template v-else-if="column.key === 'speed'">
                        {{ speed(record.speedBps) }}
                    </template>
                    <template v-else-if="column.key === 'status'">
                        <a-tag :color="localColor(record.status)">{{ statusText(record.status) }}</a-tag>
                        <!-- bodyCell 里不用 a-tooltip，改原生 title，减少无意义的 slot 告警 -->
                        <span v-if="record.error" class="hint" :title="record.error">详情</span>
                    </template>
                </template>
            </a-table>
        </a-card>
    </div>
</template>
