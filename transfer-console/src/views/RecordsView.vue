<script setup lang="ts">
/**
 * 文件记录（t_file_record）运维视图。
 *
 * <p>回答的是「库里到底记了什么」：归属目录、来源入口、配额主体、上传方 IP，
 * 以及那条记录能不能当秒传源（只有服务端亲自算过哈希的记录才算）。</p>
 *
 * <p>注意这里显示的是**记录**，不是磁盘：直接拷进目录、没走本服务的文件不会有记录，
 * 反过来记录也可能因为手工删文件而与磁盘漂移。要看磁盘实况去文件页。</p>
 */
import { computed, onMounted, reactive, ref } from 'vue';
import {
    DeleteOutlined,
    ReloadOutlined,
    SafetyCertificateOutlined,
    SearchOutlined,
} from '@ant-design/icons-vue';
import { client, describeError, type FileRecordView, type OrphanItemView } from '@/lib/sdk';
import { bytes, iconOf } from '@/lib/format';
import { notifyQuotaChanged } from '@/lib/events';
import { toast } from '@/lib/toast';
import { browse, ensureRoots } from '@/stores/browse';

const PAGE_SIZE = 20;

/** 筛选项；status 用 undefined 表示不限（0 在用 / 1 回收站） */
const filters = reactive({
    rootId: undefined as string | undefined,
    status: undefined as 0 | 1 | undefined,
    keyword: '',
});

const rows = ref<FileRecordView[]>([]);
const total = ref(0);
const page = ref(0);
const loading = ref(false);
const error = ref('');
/** 全库统计不随筛选变化，用来对比「筛出来的」和「总共的」 */
const activeCount = ref(0);
const recycledCount = ref(0);
/** 正在重算哈希的 fileId 集合，用来按行禁用按钮 */
const verifying = ref<Set<string>>(new Set());

/**
 * 失效记录扫描与清理的界面状态。
 *
 * <p>扫描是按 id 游标分批的，一次请求只扫一段，所以这里的计数是「多轮累积」的结果，
 * 明细只保留前 {@link SAMPLE_LIMIT} 条（服务端本身也只回传 200 条），
 * 但清理走的是「按条件」模式，不依赖这份明细——服务端会重新扫一遍。</p>
 */
const orphanOpen = ref(false);
const orphanScanning = ref(false);
const orphanCleaning = ref(false);
const orphanScanned = ref(0);
const orphanMissing = ref(0);
const orphanNotFile = ref(0);
const orphanUnknown = ref(0);
const orphanBytes = ref(0);
const orphanItems = ref<OrphanItemView[]>([]);
const orphanResult = ref('');
const orphanError = ref('');

/** 明细最多展示多少条，和服务端的 SAMPLE 保持一致 */
const SAMPLE_LIMIT = 200;
/** 单次扫描/清理最多循环多少轮，防止 hasMore 一直为 true 时打不住 */
const MAX_ROUNDS = 20;
/** 单页扫描条数，服务端会夹在 100~5000 */
const SCAN_PAGE = 2000;

const columns = [
    { title: '文件', key: 'name', ellipsis: true },
    { title: '安全目录', key: 'root', width: 110 },
    { title: '大小', key: 'size', width: 100, align: 'right' as const },
    { title: '来源', key: 'source', width: 96 },
    { title: '主体', key: 'owner', width: 130, ellipsis: true },
    { title: '上传方 IP', key: 'ip', width: 130 },
    { title: '状态', key: 'status', width: 96 },
    { title: '秒传源', key: 'hash', width: 150 },
    { title: '创建时间', key: 'time', width: 168 },
];

const pagination = computed(() => ({
    current: page.value + 1,
    pageSize: PAGE_SIZE,
    total: total.value,
    showSizeChanger: false,
    size: 'small' as const,
    showTotal: (n: number) => `共 ${n} 条`,
}));

/**
 * 拉一页记录。
 *
 * @param keepPage true 沿用当前页；false 回第一页
 */
async function load(keepPage = true): Promise<void> {
    loading.value = true;
    error.value = '';
    if (!keepPage) {
        page.value = 0;
    }
    try {
        const data = await client.adminRecords({
            rootId: filters.rootId || undefined,
            status: filters.status,
            keyword: filters.keyword.trim() || undefined,
            page: page.value,
            size: PAGE_SIZE,
        });
        rows.value = data.page.content || [];
        total.value = data.page.total || 0;
        activeCount.value = data.activeCount || 0;
        recycledCount.value = data.recycledCount || 0;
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

function onPageChange(p: { current?: number }): void {
    page.value = Math.max(0, (p.current || 1) - 1);
    void load(true);
}

function search(): void {
    void load(false);
}

function reset(): void {
    filters.rootId = undefined;
    filters.status = undefined;
    filters.keyword = '';
    void load(false);
}

/** a-table 插槽里的 record 是 Record<string, any>，这里收口一次转型 */
function asRecord(row: unknown): FileRecordView {
    return row as FileRecordView;
}

/**
 * 让服务端重算整文件哈希并标为已校验。
 *
 * <p>超大文件同步算会顶到 HTTP 超时，接口会先把请求排进后台并返回 verifyQueued=true，
 * 这时只能提示「稍后刷新」，不要傻等。</p>
 *
 * @param row 表格行
 */
async function verify(row: FileRecordView): Promise<void> {
    if (!row.fileId) {
        toast('err', '这条记录没有 fileId，无法重算');
        return;
    }
    verifying.value = new Set(verifying.value).add(row.fileId);
    try {
        const view = await client.adminVerifyRecord(row.fileId);
        if (view.verifyQueued) {
            toast('info', '已排入后台校验，稍后刷新看结果');
        } else {
            toast('ok', view.sha256Verified ? '哈希已重算并标记为已校验' : '哈希已重算');
        }
        await load(true);
    } catch (e) {
        toast('err', '重算失败：' + describeError(e));
    } finally {
        const next = new Set(verifying.value);
        next.delete(row.fileId);
        verifying.value = next;
    }
}

/**
 * 扫描失效记录：库里有记录、磁盘上已经没有文件。
 *
 * <p>按 id 游标循环，直到服务端说没有下一批、或到达轮数上限。只统计「文件不存在」与
 * 「不是普通文件」；「无法判断」（权限不足、网络盘断开、安全目录已移除）单独计数并提示，
 * 这些记录服务端不会删。</p>
 */
async function scanOrphans(): Promise<void> {
    orphanOpen.value = true;
    orphanScanning.value = true;
    orphanError.value = '';
    orphanResult.value = '';
    orphanScanned.value = 0;
    orphanMissing.value = 0;
    orphanNotFile.value = 0;
    orphanUnknown.value = 0;
    orphanBytes.value = 0;
    orphanItems.value = [];
    try {
        let cursor: number | undefined;
        for (let round = 0; round < MAX_ROUNDS; round += 1) {
            const result = await client.adminOrphans({
                rootId: filters.rootId || undefined,
                // 只扫在用记录：回收站里的记录迟早会被定时清理，提前删行会让用户失去恢复机会
                status: 0,
                cursor,
                limit: SCAN_PAGE,
            });
            orphanScanned.value += result.scanned;
            orphanMissing.value += result.missingCount;
            orphanNotFile.value += result.notFileCount;
            orphanUnknown.value += result.unknownCount;
            orphanBytes.value += result.orphanBytes;
            if (orphanItems.value.length < SAMPLE_LIMIT) {
                orphanItems.value.push(...result.items.slice(0, SAMPLE_LIMIT - orphanItems.value.length));
            }
            if (!result.hasMore || result.nextCursor == null) {
                break;
            }
            cursor = result.nextCursor;
        }
    } catch (e) {
        orphanError.value = describeError(e);
    } finally {
        orphanScanning.value = false;
    }
}

/**
 * 清理失效记录。
 *
 * <p>走「按条件清理」而不是把明细里的 fileId 传回去：明细最多 200 条，扫出几千条时传不全，
 * 服务端重新扫一遍反而能保证删除范围和刚才看到的统计口径一致。{@code confirm} 是接口层的硬门槛，
 * 少传会直接 40027。</p>
 */
async function purgeOrphans(): Promise<void> {
    orphanCleaning.value = true;
    orphanError.value = '';
    try {
        let deleted = 0;
        let freed = 0;
        for (let round = 0; round < MAX_ROUNDS; round += 1) {
            const result = await client.adminPurgeOrphans({
                all: true,
                confirm: true,
                rootId: filters.rootId || undefined,
                status: 0,
            });
            deleted += result.deleted;
            freed += result.freedBytes;
            if (!result.hasMore) {
                break;
            }
        }
        toast('ok', `已清理 ${deleted} 条失效记录`);
        // 清完立刻重扫：明细里已经删掉的条目不该继续显示，计数也要重新归零
        await scanOrphans();
        orphanResult.value = `已清理 ${deleted} 条，释放账本 ${bytes(freed)}`;
        await load(true);
        // 失效记录虚占配额，删行之后账本变小了，侧栏那根配额条要跟着动
        notifyQuotaChanged();
    } catch (e) {
        orphanError.value = describeError(e);
    } finally {
        orphanCleaning.value = false;
    }
}

onMounted(async () => {
    await ensureRoots();
    await load(false);
});
</script>

<template>
    <div class="page">
        <div class="page-head">
            <h2>文件记录</h2>
            <a-tag color="blue">在用 {{ activeCount }}</a-tag>
            <a-tag color="default">回收站 {{ recycledCount }}</a-tag>
            <span class="page-spacer"></span>
            <a-button size="small" danger @click="scanOrphans">
                <template #icon><DeleteOutlined /></template>
                扫描失效记录
            </a-button>
            <a-button size="small" @click="load(true)">
                <template #icon><ReloadOutlined /></template>
                刷新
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
            <a-select
                v-model:value="filters.status"
                style="width: 130px"
                size="small"
                allow-clear
                placeholder="全部状态"
                :options="[
                    { value: 0, label: '在用' },
                    { value: 1, label: '回收站' },
                ]"
            />
            <a-input
                v-model:value="filters.keyword"
                size="small"
                class="filter"
                allow-clear
                placeholder="路径 / 文件名 / fileId"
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
                :locale="{ emptyText: '没有符合条件的记录' }"
                row-key="fileId"
                size="middle"
                :scroll="{ x: 1180 }"
                @change="onPageChange"
            >
                <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'name'">
                        <div class="fname">
                            <span class="ico">{{ iconOf(record.originalName, false) }}</span>
                            <span class="name">{{ record.originalName }}</span>
                            <span class="sub">{{ record.relPath }}</span>
                        </div>
                    </template>
                    <template v-else-if="column.key === 'root'">
                        {{ record.rootId }}
                    </template>
                    <template v-else-if="column.key === 'size'">
                        {{ bytes(record.size) }}
                    </template>
                    <template v-else-if="column.key === 'source'">
                        <a-tag class="tight-tag">{{ record.source }}</a-tag>
                    </template>
                    <template v-else-if="column.key === 'owner'">
                        {{ record.ownerSubject || '—' }}
                    </template>
                    <template v-else-if="column.key === 'ip'">
                        {{ record.clientIp || '—' }}
                    </template>
                    <template v-else-if="column.key === 'status'">
                        <a-tag :color="record.status === 1 ? 'default' : 'green'">
                            {{ record.status === 1 ? '回收站' : '在用' }}
                        </a-tag>
                    </template>
                    <template v-else-if="column.key === 'hash'">
                        <a-tag :color="record.sha256Verified ? 'green' : 'default'" class="tight-tag">
                            {{ record.sha256Verified ? '已校验' : record.sha256 ? '未校验' : '无哈希' }}
                        </a-tag>
                        <a-button
                            size="small"
                            type="link"
                            :loading="verifying.has(record.fileId)"
                            @click="verify(asRecord(record))"
                        >
                            <template #icon><SafetyCertificateOutlined /></template>
                            重算
                        </a-button>
                    </template>
                    <template v-else-if="column.key === 'time'">
                        {{ record.createTime }}
                    </template>
                </template>
            </a-table>
        </a-card>

        <div class="hint" style="margin-top: 10px">
            秒传只认「已校验」的记录：哈希必须是服务端自己算出来的。
            升级前落库的记录都是未校验，重算一次才会成为秒传源。
        </div>

        <a-modal
            v-model:open="orphanOpen"
            title="失效文件记录"
            :footer="null"
            :mask-closable="!orphanScanning && !orphanCleaning"
            width="680px"
        >
            <a-spin :spinning="orphanScanning" :tip="'正在扫描磁盘… 已检查 ' + orphanScanned + ' 条'">
                <a-alert v-if="orphanError" type="error" show-icon :message="orphanError" />

                <template v-else>
                    <a-descriptions size="small" bordered :column="2">
                        <a-descriptions-item label="已扫描">{{ orphanScanned }} 条</a-descriptions-item>
                        <a-descriptions-item label="可清理">
                            <a-tag color="red">{{ orphanMissing + orphanNotFile }} 条</a-tag>
                        </a-descriptions-item>
                        <a-descriptions-item label="文件不存在">{{ orphanMissing }} 条</a-descriptions-item>
                        <a-descriptions-item label="不是普通文件">{{ orphanNotFile }} 条</a-descriptions-item>
                        <a-descriptions-item label="无法判断">{{ orphanUnknown }} 条</a-descriptions-item>
                        <a-descriptions-item label="释放账本">{{ bytes(orphanBytes) }}</a-descriptions-item>
                    </a-descriptions>

                    <a-alert
                        v-if="orphanUnknown > 0"
                        class="block-gap"
                        type="warning"
                        show-icon
                        message="有记录无法判断，已跳过不删"
                        description="这些记录因权限不足、网络盘断开或安全目录已从配置移除而读不到属性。修好权限后再扫一次，不要盲目清理。"
                    />

                    <a-alert v-if="orphanResult" class="block-gap" type="success" show-icon :message="orphanResult" />

                    <div v-if="orphanItems.length" class="orphan-list">
                        <div v-for="item in orphanItems" :key="item.fileId" class="orphan-row">
                            <span class="orphan-path">{{ item.rootId }}/{{ item.relPath }}</span>
                            <a-tag color="red">{{ item.reason }}</a-tag>
                        </div>
                    </div>
                    <div v-else-if="!orphanScanning" class="hint" style="margin-top: 12px">
                        没有发现失效记录：库里每一条都能在磁盘上找到对应文件。
                    </div>

                    <div class="orphan-foot">
                        <a-button size="small" :loading="orphanScanning" @click="scanOrphans">
                            重新扫描
                        </a-button>
                        <a-popconfirm
                            v-if="orphanMissing + orphanNotFile > 0"
                            title="只删数据库记录，磁盘上本来就没有文件。确定清理？"
                            ok-text="清理"
                            cancel-text="取消"
                            @confirm="purgeOrphans"
                        >
                            <a-button danger size="small" :loading="orphanCleaning">
                                清理 {{ orphanMissing + orphanNotFile }} 条
                            </a-button>
                        </a-popconfirm>
                    </div>
                </template>
            </a-spin>
        </a-modal>
    </div>
</template>

<style scoped>
/**
 * 失效记录明细列表。
 *
 * <p>弹窗内容由本组件渲染，元素上带 data-v 属性，所以 scoped 样式对挂在 body 下的
 * modal 内容同样生效，不需要丢到全局 main.css 里去。</p>
 */
.orphan-list {
    max-height: 220px;
    overflow: auto;
    margin-top: 12px;
    padding: 4px 10px;
    border: 1px solid #f0f0f0;
    border-radius: 6px;
}

.orphan-row {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 4px 0;
    font-size: 12px;
}

/* 路径可能很长，必须能收缩：min-width:0 是让 flex 子项真正允许被压缩的关键 */
.orphan-path {
    flex: 1 1 auto;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}

.orphan-foot {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
    margin-top: 16px;
}
</style>
