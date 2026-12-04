<script setup lang="ts">
/**
 * 审计日志（t_audit_log）。
 *
 * <p>只读视图。筛选维度按实际排障顺序排：先看动作（谁失败了）、再看结果、再看主体，
 * 日期范围放在最后——绝大多数时候人只关心「刚才那十分钟」。</p>
 */
import { computed, onMounted, reactive, ref } from 'vue';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import { client, describeError, type AuditLogView } from '@/lib/sdk';
import { copyText } from '@/lib/clipboard';

const PAGE_SIZE = 20;

/**
 * 动作清单，与 {@code com.zhangfuxing.profileservice.filetransfer.enums.AuditAction} 一一对应。
 *
 * <p>服务端没有「列出枚举」的接口，所以这里抄一份；
 * 加枚举值时要同步改这里，否则新动作只能在「全部动作」里看到。</p>
 */
const ACTIONS = [
    'UPLOAD_ONE',
    'HUGE_INIT',
    'HUGE_INIT_BATCH',
    'HUGE_CHUNK',
    'HUGE_COMPLETE',
    'HUGE_STATUS',
    'HUGE_CANCEL',
    'HUGE_STATUS_BATCH',
    'DOWNLOAD',
    'FILE_INFO',
    'FILE_LINK',
    'FILE_DELETE',
    'FILE_DELETE_BATCH',
    'FILE_RESTORE',
    'FILE_PURGE',
    'RECYCLE_CLEAR',
    'STORAGE_ROOT_LIST',
    'STORAGE_TREE',
    'STORAGE_MKDIR',
    'STORAGE_RMDIR',
    'AUTH_REJECT',
    'AUTH_SESSION',
    'UPLOAD_CRC_MISMATCH',
    'STORAGE_REJECT',
    'RECORD_VERIFY',
    'API_KEY_CREATE',
    'API_KEY_REVOKE',
    'API_KEY_ROTATE',
    'API_KEY_RESTORE',
    'API_KEY_DELETE',
    'API_KEY_SESSION_TYPE',
    'UPLOAD_SINGLE',
    'UPLOAD_BATCH',
    'UPLOAD_ZIP',
    'UPLOAD_INSTANT',
    'OTHER',
];

const filters = reactive({
    action: undefined as string | undefined,
    success: undefined as 0 | 1 | undefined,
    principal: '',
    keyword: '',
    /** [起, 止]，yyyy-MM-dd；range-picker 的 value-format 保证不是 dayjs 对象 */
    range: undefined as [string, string] | undefined,
});

const rows = ref<AuditLogView[]>([]);
const total = ref(0);
const page = ref(0);
const loading = ref(false);
const error = ref('');

const columns = [
    { title: '时间', key: 'time', width: 168 },
    { title: '主体', key: 'principal', width: 130, ellipsis: true },
    { title: '动作', key: 'action', width: 170 },
    { title: '结果', key: 'result', width: 100 },
    { title: '耗时', key: 'cost', width: 84, align: 'right' as const },
    { title: '路径 / URI', key: 'uri', ellipsis: true },
    { title: '消息', key: 'message', width: 220, ellipsis: true },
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
 * 拉一页审计。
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
        const data = await client.adminAudits({
            action: filters.action || undefined,
            success: filters.success,
            principal: filters.principal.trim() || undefined,
            keyword: filters.keyword.trim() || undefined,
            from: filters.range?.[0],
            to: filters.range?.[1],
            page: page.value,
            size: PAGE_SIZE,
        });
        rows.value = data.content || [];
        total.value = data.total || 0;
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
    filters.action = undefined;
    filters.success = undefined;
    filters.principal = '';
    filters.keyword = '';
    filters.range = undefined;
    void load(false);
}

/** a-table 插槽里的 record 是 Record<string, any>，这里收口一次转型 */
function asLog(row: unknown): AuditLogView {
    return row as AuditLogView;
}

/** 复制一条日志的关键字段，方便贴到问题单里 */
async function copyRow(row: AuditLogView): Promise<void> {
    const line = [
        row.createTime,
        row.principal,
        row.action,
        row.success === 1 ? 'OK' : 'FAIL ' + row.httpStatus,
        row.httpMethod,
        row.uri,
        row.message || '',
    ].join(' | ');
    await copyText(line, '已复制这一行');
}

onMounted(() => {
    void load(false);
});
</script>

<template>
    <div class="page">
        <div class="page-head">
            <h2>审计日志</h2>
            <a-tag>{{ total }} 条</a-tag>
            <span class="page-spacer"></span>
            <a-button size="small" @click="load(true)">
                <template #icon><ReloadOutlined /></template>
                刷新
            </a-button>
        </div>

        <div class="toolbar">
            <a-select
                v-model:value="filters.action"
                size="small"
                allow-clear
                show-search
                placeholder="全部动作"
                style="width: 190px"
                :options="ACTIONS.map((a) => ({ value: a, label: a }))"
            />
            <a-select
                v-model:value="filters.success"
                size="small"
                allow-clear
                placeholder="全部结果"
                style="width: 120px"
                :options="[
                    { value: 1, label: '成功' },
                    { value: 0, label: '失败' },
                ]"
            />
            <a-input
                v-model:value="filters.principal"
                size="small"
                allow-clear
                placeholder="主体"
                style="width: 140px"
                @press-enter="search"
            />
            <a-input
                v-model:value="filters.keyword"
                size="small"
                allow-clear
                placeholder="URI / 路径 / 消息"
                style="width: 200px"
                @press-enter="search"
            />
            <a-range-picker
                v-model:value="filters.range"
                size="small"
                value-format="YYYY-MM-DD"
                :placeholder="['起始日期', '结束日期']"
                style="width: 240px"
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
                :locale="{ emptyText: '没有符合条件的日志' }"
                row-key="id"
                size="middle"
                :scroll="{ x: 1100 }"
                @change="onPageChange"
            >
                <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'time'">
                        {{ record.createTime }}
                    </template>
                    <template v-else-if="column.key === 'principal'">
                        <span :title="record.authMode">{{ record.principal || '—' }}</span>
                    </template>
                    <template v-else-if="column.key === 'action'">
                        <a-tag class="tight-tag">{{ record.action }}</a-tag>
                    </template>
                    <template v-else-if="column.key === 'result'">
                        <a-tag :color="record.success === 1 ? 'success' : 'error'">
                            {{ record.success === 1 ? '成功' : '失败 ' + record.httpStatus }}
                        </a-tag>
                    </template>
                    <template v-else-if="column.key === 'cost'">
                        {{ record.costMs ?? 0 }} ms
                    </template>
                    <template v-else-if="column.key === 'uri'">
                        <a-tooltip :title="record.uri">
                            <span class="audit-uri">{{ record.relPath || record.uri }}</span>
                        </a-tooltip>
                    </template>
                    <template v-else-if="column.key === 'message'">
                        <a-tooltip v-if="record.message" :title="record.message">
                            <span>{{ record.message }}</span>
                        </a-tooltip>
                        <span v-else class="hint">—</span>
                        <a-button size="small" type="link" @click="copyRow(asLog(record))">复制</a-button>
                    </template>
                </template>
            </a-table>
        </a-card>

        <div class="hint" style="margin-top: 10px">
            `authMode` 说明这条记录是怎么认证的：KEY（直接带 Key）、BEARER（浏览器票据）、
            SIGN（签名链接，主体显示 signed-link）、NONE（匿名）。分片请求默认不逐条记，只记 init / complete。
        </div>
    </div>
</template>

<style scoped>
/* URI 可能很长，单行截断，完整值放 tooltip */
.audit-uri {
    display: inline-block;
    max-width: 100%;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    vertical-align: bottom;
}
</style>
