<script setup lang="ts">
/**
 * 上传会话（t_upload_session）。
 *
 * <p>这一页解决的是「临时文件在别处看不见」：分片上传在 init 时就于目标目录预分配了一个
 * 等于整个文件大小的 `.xxx.uploading`，它既不在文件页也不在回收站里。
 * 关掉标签页之后客户端不再发分片，这个文件只能等空闲超时回收——这里能看到它、也能立刻取消。</p>
 *
 * <p>表里只有还在传的会话：传完、取消、空闲回收都是直接删行，所以没有「状态」这个维度，
 * 也没有历史可翻。要判断一条是死是活，看「空闲」多久。</p>
 *
 * <p>刷新页面不会自动取消，正是为了保住断点续传，所以「清干净」这件事必须由人显式点。</p>
 */
import { computed, onMounted, reactive, ref } from 'vue';
import { ClearOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import {
    client,
    describeError,
    type SessionPage,
    type UploadSessionView,
} from '@/lib/sdk';
import { bytes } from '@/lib/format';
import { toast } from '@/lib/toast';
import { confirmBox } from '@/lib/confirm';
import { browse, ensureRoots } from '@/stores/browse';

/** 服务端页码从 0 开始，antd 的 current 从 1 开始，换算只在这一层做 */
const PAGE_SIZE = 20;

/** 筛选项：空串表示不限，发给 SDK 前统一清掉 */
const filters = reactive({
    rootId: undefined as string | undefined,
    keyword: '',
    idleMinutes: undefined as number | undefined,
});

const rows = ref<UploadSessionView[]>([]);
const total = ref(0);
const page = ref(0);
const loading = ref(false);
const error = ref('');

/** 汇总（在途数 / 占用 / 空闲超阈值）与列表来自同一个响应，保证数字和行数对得上 */
const summary = ref<Pick<
    SessionPage,
    'inFlightCount' | 'inFlightBytes' | 'staleCount' | 'staleBytes' | 'staleMinutes'
> | null>(null);

const columns = [
    { title: '路径', key: 'path', ellipsis: true },
    { title: '大小', key: 'size', width: 110, align: 'right' as const },
    { title: '进度', key: 'progress', width: 190 },
    { title: '临时文件', key: 'temp', width: 140 },
    { title: '空闲', key: 'idle', width: 110 },
    { title: '上传方', key: 'who', width: 170, ellipsis: true },
    { title: '创建时间', key: 'time', width: 168 },
    { title: '操作', key: 'act', width: 88, align: 'right' as const },
];

/** antd 的分页配置：只换页码，不换每页条数（服务端上限 100，这里固定 20 更稳定） */
const pagination = computed(() => ({
    current: page.value + 1,
    pageSize: PAGE_SIZE,
    total: total.value,
    showSizeChanger: false,
    size: 'small' as const,
    showTotal: (n: number) => `共 ${n} 条`,
}));

/**
 * 拉一页会话。
 *
 * @param keepPage true 表示沿用当前页（刷新 / 取消后用），false 表示回到第一页（改筛选后用）
 */
async function load(keepPage = true): Promise<void> {
    loading.value = true;
    error.value = '';
    if (!keepPage) {
        page.value = 0;
    }
    try {
        const data = await client.adminSessions({
            rootId: filters.rootId || undefined,
            keyword: filters.keyword.trim() || undefined,
            idleMinutes: filters.idleMinutes,
            page: page.value,
            size: PAGE_SIZE,
        });
        rows.value = data.page.content || [];
        total.value = data.page.total || 0;
        summary.value = {
            inFlightCount: data.inFlightCount,
            inFlightBytes: data.inFlightBytes,
            staleCount: data.staleCount,
            staleBytes: data.staleBytes,
            staleMinutes: data.staleMinutes,
        };
        // 删到空页时回退一页，免得停在空白页上让人以为没数据
        if (!rows.value.length && page.value > 0) {
            page.value -= 1;
            await load(true);
        }
    } catch (e) {
        error.value = describeError(e);
        rows.value = [];
        total.value = 0;
    } finally {
        loading.value = false;
    }
}

/** a-table 的翻页回调；页码从 1 变回 0 基 */
function onPageChange(p: { current?: number }): void {
    page.value = Math.max(0, (p.current || 1) - 1);
    void load(true);
}

/** 改筛选：回到第一页再查 */
function search(): void {
    void load(false);
}

/** 清空筛选条件 */
function reset(): void {
    filters.rootId = undefined;
    filters.keyword = '';
    filters.idleMinutes = undefined;
    void load(false);
}

/** a-table 的 bodyCell 插槽把 record 声明成 Record<string, any>，这里收口一次转型 */
function asSession(row: unknown): UploadSessionView {
    return row as UploadSessionView;
}

/**
 * 取消一个会话：连临时文件一起删，释放预分配的空间。
 *
 * @param row 表格行
 */
async function cancel(row: UploadSessionView): Promise<void> {
    const ok = await confirmBox({
        title: '取消这个上传会话？',
        message: `${row.relPath}\n预分配的临时文件会被删除，已传的分片作废，之后只能重新上传。`,
        okText: '取消会话',
        cancelText: '保持不动',
        danger: true,
    });
    if (!ok) {
        return;
    }
    try {
        const r = await client.adminCancelSession(row.uploadId);
        if (r.cancelled > 0) {
            toast('ok', `已取消，释放 ${bytes(r.bytesFreed)}`);
        } else {
            toast('info', '这个会话已经不在了，可能刚传完或刚被清理');
        }
        await load(true);
    } catch (e) {
        toast('err', '取消失败：' + describeError(e));
    }
}

/** 批量清理：阈值取筛选里的「空闲 ≥ 分钟」，没填就按服务端默认 30 分钟 */
async function cleanup(): Promise<void> {
    const idleMinutes = filters.idleMinutes ?? 30;
    const ok = await confirmBox({
        title: `清理空闲 ≥ ${idleMinutes} 分钟的会话？`,
        message:
            idleMinutes === 0
                ? '阈值为 0 表示所有上传中的会话都会被取消，包括正在传的。确认继续？'
                : '这些会话的临时文件会被删除，对应的客户端如果还在传会收到 404，需要重新上传。',
        okText: '开始清理',
        danger: true,
    });
    if (!ok) {
        return;
    }
    try {
        const r = await client.adminCleanupSessions({
            idleMinutes,
            rootId: filters.rootId || undefined,
        });
        toast(
            'ok',
            `清理完成：取消 ${r.cancelled} 个，跳过 ${r.skipped} 个，释放 ${bytes(r.bytesFreed)}`,
        );
        await load(true);
    } catch (e) {
        toast('err', '清理失败：' + describeError(e));
    }
}

onMounted(async () => {
    // 目录下拉要用 roots；这里只补数据，不动文件页的当前目录
    await ensureRoots();
    await load(false);
});
</script>

<template>
    <div class="page">
        <div class="page-head">
            <h2>上传会话</h2>
            <a-tag v-if="summary">
                在途 {{ summary.inFlightCount }} 个 · 占用 {{ bytes(summary.inFlightBytes) }}
            </a-tag>
            <a-tag v-if="summary && summary.staleCount" color="warning">
                空闲超 {{ summary.staleMinutes }} 分钟的 {{ summary.staleCount }} 个 ·
                {{ bytes(summary.staleBytes) }}
            </a-tag>
            <span class="page-spacer"></span>
            <a-button size="small" @click="load(true)">
                <template #icon><ReloadOutlined /></template>
                刷新
            </a-button>
            <a-button size="small" danger @click="cleanup">
                <template #icon><ClearOutlined /></template>
                批量清理
            </a-button>
        </div>

        <div class="toolbar">
            <a-select
                v-model:value="filters.rootId"
                size="small"
                allow-clear
                placeholder="全部目录"
                style="width: 150px"
                :options="browse.roots.map((r) => ({ value: r.id, label: r.name }))"
            />
            <a-input-number
                v-model:value="filters.idleMinutes"
                size="small"
                :min="0"
                placeholder="空闲 ≥ 分钟"
                style="width: 140px"
            />
            <a-input
                v-model:value="filters.keyword"
                size="small"
                class="filter"
                allow-clear
                placeholder="路径 / 文件名 / uploadId"
                @press-enter="search"
            />
            <a-button size="small" type="primary" @click="search">
                <template #icon><SearchOutlined /></template>
                查询
            </a-button>
            <a-button size="small" @click="reset">重置</a-button>
        </div>

        <a-alert
            v-if="error"
            type="error"
            show-icon
            class="block-gap"
            :message="'读取失败：' + error"
        />

        <a-card size="small">
            <a-table
                :columns="columns"
                :data-source="rows"
                :loading="loading"
                :pagination="pagination"
                :locale="{ emptyText: '没有符合条件的会话' }"
                row-key="uploadId"
                size="middle"
                :scroll="{ x: 1080 }"
                @change="onPageChange"
            >
                <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'path'">
                        <div class="fname">
                            <span class="ico">📄</span>
                            <span class="name">{{ record.fileName }}</span>
                            <span class="sub">{{ record.rootId }} / {{ record.relPath }}</span>
                        </div>
                    </template>
                    <template v-else-if="column.key === 'size'">
                        {{ bytes(record.totalSize) }}
                    </template>
                    <template v-else-if="column.key === 'progress'">
                        <!-- 分片数字自己排，不塞进 a-progress 的 info：几百片的读数在窄列里会被截断 -->
                        <div class="prog">
                            <a-progress
                                class="prog-bar"
                                size="small"
                                :show-info="false"
                                :percent="
                                    record.chunkCount
                                        ? Math.round((record.uploadedCount / record.chunkCount) * 100)
                                        : 0
                                "
                            />
                            <span class="prog-num">
                                {{ record.uploadedCount }}/{{ record.chunkCount }}
                            </span>
                        </div>
                    </template>
                    <template v-else-if="column.key === 'temp'">
                        <a-tag v-if="record.tempExists" color="default">
                            {{ bytes(record.tempBytes) }}
                        </a-tag>
                        <a-tag v-else color="error">已丢失</a-tag>
                    </template>
                    <template v-else-if="column.key === 'idle'">
                        {{
                            record.idleSeconds >= 3600
                                ? Math.round(record.idleSeconds / 3600) + ' 小时'
                                : Math.max(0, Math.round(record.idleSeconds / 60)) + ' 分钟'
                        }}
                    </template>
                    <template v-else-if="column.key === 'who'">
                        {{ record.ownerSubject || record.clientIp || '—' }}
                    </template>
                    <template v-else-if="column.key === 'time'">
                        {{ record.createTime }}
                    </template>
                    <template v-else-if="column.key === 'act'">
                        <a-button size="small" danger @click="cancel(asSession(record))">
                            取消
                        </a-button>
                    </template>
                </template>
            </a-table>
        </a-card>

        <div class="hint" style="margin-top: 10px">
            分片上传在 init 时就在目标目录里预分配了 `.xxx.uploading`，大小等于整个文件。
            刷新或关掉标签页不会自动取消（那会毁掉断点续传），所以空闲会话只能在这里清。
            传完、取消、回收都会直接把会话删掉，这张表里不会留下历史。
        </div>
    </div>
</template>

<style scoped>
/* 进度条吃掉剩余宽度，读数固定靠自己那一列位置，窄屏下也不会被裁 */
.prog {
    display: flex;
    align-items: center;
    gap: 8px;
}

.prog-bar {
    flex: 1 1 auto;
    min-width: 40px;
    margin-bottom: 0;
}

.prog-num {
    flex: none;
    font-size: 12px;
    font-variant-numeric: tabular-nums;
    color: rgba(0, 0, 0, 0.65);
    white-space: nowrap;
}
</style>
