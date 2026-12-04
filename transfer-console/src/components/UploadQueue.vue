<script setup lang="ts">
import { computed } from 'vue';
import { CloseOutlined, CloudUploadOutlined } from '@ant-design/icons-vue';
import { bytes, percent, speed, statusText } from '@/lib/format';
import { browse, expand, refresh } from '@/stores/browse';
import { cancel, clearFinished, hasFinished, queue, run, totals } from '@/stores/queue';

const sum = computed(() => totals());
const busy = computed(() => queue.running);
const totalPercent = computed(() => percent(sum.value.uploaded, sum.value.bytes));

const MB = 1024 * 1024;

/** 并发数：一个文件内部同时发几个分片 */
const concurrencyOptions = [1, 2, 4, 8].map((n) => ({ value: n, label: String(n) }));

/** 分片大小：服务端允许 1MB~256MB，这里只给常用档 */
const chunkOptions = [4, 8, 16, 32, 64].map((n) => ({ value: n * MB, label: n + ' MB' }));

/** 重名处理，取值和后端 overwritePolicy 一致 */
const policyOptions = [
    { value: 'rename', label: '自动改名' },
    { value: 'overwrite', label: '覆盖已有' },
    { value: 'skip', label: '跳过已有' },
    { value: 'fail', label: '直接报错' },
];

/** 限速下拉用 MB/s，队列里存的是字节/秒，这里双向换算 */
const speedMb = computed({
    get: () => Math.round(queue.maxSpeed / MB),
    set: (value: number) => {
        queue.maxSpeed = value * MB;
    },
});

const speedOptions = [
    { value: 0, label: '不限' },
    { value: 1, label: '1 MB/s' },
    { value: 5, label: '5 MB/s' },
    { value: 10, label: '10 MB/s' },
    { value: 20, label: '20 MB/s' },
];

function localStatus(status: string): 'normal' | 'success' | 'exception' | 'active' {
    if (status === 'done') {
        return 'success';
    }
    if (status === 'error') {
        return 'exception';
    }
    return status === 'uploading' ? 'active' : 'normal';
}

async function start(): Promise<void> {
    await run(browse.rootId);
    await refresh();
    await expand(browse.path, true);
}
</script>

<template>
    <section v-if="queue.items.length" class="queue-dock">
        <a-card size="small" :bordered="false" class="queue-card" :body-style="{ padding: '10px 12px' }">
            <template #title>
                <a-space :size="6">
                    <b>上传队列</b>
                    <a-tag :color="sum.failed ? 'orange' : 'blue'">{{ sum.done }}/{{ queue.items.length }}</a-tag>
                </a-space>
            </template>
            <template #extra>
                <a-button type="link" size="small" @click="queue.open = !queue.open">
                    {{ queue.open ? '收起' : '展开' }}
                </a-button>
            </template>

            <div v-if="queue.open" class="qlist">
                <div v-for="item in queue.items" :key="item.id" class="qitem">
                    <div class="qrow">
                        <span class="qname" :title="item.relPath">{{ item.relPath }}</span>
                        <a-tag
                            :color="item.status === 'done' ? 'success' : item.status === 'error' ? 'error' : item.status === 'uploading' ? 'processing' : 'default'"
                        >
                            {{ statusText(item.status) }}
                        </a-tag>
                        <a-button
                            v-if="item.status === 'uploading' || item.status === 'pending'"
                            type="text"
                            size="small"
                            danger
                            title="取消（服务端断点保留）"
                            @click="cancel(item)"
                        >
                            <template #icon><CloseOutlined /></template>
                        </a-button>
                    </div>
                    <a-progress
                        :percent="percent(item.uploaded, item.size)"
                        size="small"
                        :status="localStatus(item.status) === 'active' ? 'normal' : localStatus(item.status)"
                        :show-info="false"
                    />
                    <div class="qmeta">
                        {{ bytes(item.uploaded) }} / {{ bytes(item.size) }}
                        <span v-if="item.status === 'uploading'">· {{ speed(item.speedBps) }}</span>
                    </div>
                    <a-typography-text v-if="item.error" type="danger" class="qerr">{{ item.error }}</a-typography-text>
                </div>
            </div>

            <div class="qfoot">
                <div class="qtotal">
                    <span>{{ bytes(sum.uploaded) }} / {{ bytes(sum.bytes) }}</span>
                    <a-progress :percent="totalPercent" size="small" :show-info="false" />
                </div>
                <a-space :size="6" wrap>
                    <span class="hint">并发</span>
                    <a-select v-model:value="queue.concurrency" size="small" :options="concurrencyOptions" style="width: 66px" />
                    <span class="hint">分片</span>
                    <a-select v-model:value="queue.chunkSize" size="small" :options="chunkOptions" style="width: 88px" />
                    <span class="hint">重名</span>
                    <a-select v-model:value="queue.policy" size="small" :options="policyOptions" style="width: 104px" />
                    <span class="hint">限速</span>
                    <a-select v-model:value="speedMb" size="small" :options="speedOptions" style="width: 100px" />
                    <a-button v-if="hasFinished()" size="small" @click="clearFinished()">清空已完成</a-button>
                    <a-button type="primary" size="small" :loading="busy" @click="start">
                        <template #icon><CloudUploadOutlined /></template>
                        {{ busy ? '上传中…' : '开始上传' }}
                    </a-button>
                </a-space>
            </div>
        </a-card>
    </section>
</template>
