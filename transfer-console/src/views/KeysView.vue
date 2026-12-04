<script setup lang="ts">
/**
 * 动态密钥（t_api_key）。
 *
 * <p>这一页是整个控制台里唯一会「显示一次明文」的地方：签发和轮换的返回里带 `key`，
 * 服务端存的是 SHA-256，关掉之后谁也拿不回来。所以拿到明文必须先落到显眼的一次性卡片里，
 * 让用户自己确认已保存。</p>
 *
 * <p>配置来源的 Key（application.yml 里写的）在这里只读——停用要改配置并重启，
 * 界面上只展示前缀和权限，不给操作按钮。</p>
 */
import { computed, onMounted, reactive, ref } from 'vue';
import { CopyOutlined, KeyOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import {
    client,
    describeError,
    type ApiKeyCreated,
    type ApiKeyView,
    type PageResult,
} from '@/lib/sdk';
import { toast } from '@/lib/toast';
import { copyText } from '@/lib/clipboard';
import { confirmBox } from '@/lib/confirm';

const PAGE_SIZE = 20;

/** 列表筛选 */
const filters = reactive({
    keyword: '',
    status: undefined as 0 | 1 | 2 | undefined,
});

const rows = ref<ApiKeyView[]>([]);
const configKeys = ref<ApiKeyView[]>([]);
const pageInfo = ref<PageResult<ApiKeyView> | null>(null);
const page = ref(0);
const loading = ref(false);
const error = ref('');

/** 服务端能力开关，页面据此决定哪些控件可点 */
const capability = ref({
    dynamicEnabled: false,
    allowAdminGrant: false,
    maxExpiresDays: 0,
    maxTotal: 0,
    activeCount: 0,
    /** 两档会话的实际闲置分钟数，由服务端下发，页面不写死 30 / 480 */
    shortMinutes: 0,
    longMinutes: 0,
    longSessionEnabled: false,
});

/** 签发 / 轮换后的一次性明文，非空时显示卡片 */
const created = ref<ApiKeyCreated | null>(null);

/** 签发表单 */
const form = reactive({
    name: '',
    sessionType: 'SHORT' as 'SHORT' | 'LONG',
    /** 0 表示长期有效 */
    expiresInDays: 0,
    admin: false,
    remark: '',
});
const creating = ref(false);

const columns = [
    { title: '名称', key: 'name', width: 160, ellipsis: true },
    { title: '前缀', key: 'prefix', width: 150 },
    { title: '权限', key: 'admin', width: 90 },
    { title: '会话', key: 'session', width: 160 },
    { title: '状态', key: 'status', width: 110 },
    { title: '到期', key: 'expires', width: 160 },
    { title: '最后使用', key: 'lastUsed', width: 160 },
    { title: '签发人', key: 'by', width: 110, ellipsis: true },
    { title: '操作', key: 'act', width: 210, align: 'right' as const },
];

const pagination = computed(() => ({
    current: page.value + 1,
    pageSize: PAGE_SIZE,
    total: pageInfo.value?.total || 0,
    showSizeChanger: false,
    size: 'small' as const,
    showTotal: (n: number) => `共 ${n} 条`,
}));

/** 会话档位下拉：把分钟数拼进文案，省得用户去翻配置 */
const sessionOptions = computed(() => [
    {
        value: 'SHORT',
        label: `短会话${capability.value.shortMinutes ? ' · ' + capability.value.shortMinutes + ' 分钟' : ''}`,
    },
    {
        value: 'LONG',
        label: `长会话${capability.value.longMinutes ? ' · ' + capability.value.longMinutes + ' 分钟' : ''}`,
        disabled: !capability.value.longSessionEnabled,
    },
]);

/** 有效期下拉：超过服务端 maxExpiresDays 的选项直接不给 */
const expireOptions = computed(() => {
    const max = capability.value.maxExpiresDays;
    const fixed = [7, 30, 90, 365].filter((d) => !max || d <= max);
    return [{ value: 0, label: '长期有效' }, ...fixed.map((d) => ({ value: d, label: d + ' 天' }))];
});

/**
 * 拉列表 + 能力开关。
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
        const data = await client.adminKeys({
            keyword: filters.keyword.trim() || undefined,
            status: filters.status,
            page: page.value,
            size: PAGE_SIZE,
        });
        rows.value = data.page.content || [];
        pageInfo.value = data.page;
        configKeys.value = data.configKeys || [];
        capability.value = {
            dynamicEnabled: !!data.dynamicEnabled,
            allowAdminGrant: !!data.allowAdminGrant,
            maxExpiresDays: data.maxExpiresDays || 0,
            maxTotal: data.maxTotal || 0,
            activeCount: data.activeCount || 0,
            shortMinutes: data.sessionTtlMinutes?.SHORT || 0,
            longMinutes: data.sessionTtlMinutes?.LONG || 0,
            longSessionEnabled: !!data.longSessionEnabled,
        };
        if (!rows.value.length && page.value > 0) {
            page.value -= 1;
            await load(true);
        }
    } catch (e) {
        error.value = describeError(e);
        rows.value = [];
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

function resetFilter(): void {
    filters.keyword = '';
    filters.status = undefined;
    void load(false);
}

/** 复制到剪贴板：统一走 lib/clipboard 的两级降级 */
function copySecret(text: string): void {
    void copyText(text, '已复制明文，赶紧存好');
}

/** 签发：校验名称后调接口，明文塞进一次性卡片 */
async function create(): Promise<void> {
    const name = form.name.trim();
    if (!name) {
        toast('err', '先填主体名，它是这把 Key 的身份');
        return;
    }
    creating.value = true;
    try {
        const result = await client.adminCreateKey({
            name,
            admin: form.admin,
            expiresInDays: form.expiresInDays || undefined,
            sessionType: form.sessionType,
            remark: form.remark.trim() || undefined,
        });
        created.value = result;
        form.name = '';
        form.remark = '';
        form.admin = false;
        toast('ok', '已签发，明文只显示这一次');
        await load(false);
    } catch (e) {
        toast('err', '签发失败：' + describeError(e));
    } finally {
        creating.value = false;
    }
}

/**
 * 停用：立即生效，它换出去的浏览器票据会一起失效。可恢复。
 *
 * @param row 表格行
 */
async function revoke(row: ApiKeyView): Promise<void> {
    const ok = await confirmBox({
        title: `停用「${row.name}」？`,
        message: '立即生效：正在用这把 Key 的客户端会立刻收到鉴权失败，它换出的浏览器票据也会一起失效。之后可以恢复。',
        okText: '停用',
        danger: true,
    });
    if (!ok) {
        return;
    }
    try {
        await client.adminRevokeKey(row.keyId as string);
        toast('ok', '已停用');
        await load(true);
    } catch (e) {
        toast('err', '停用失败：' + describeError(e));
    }
}

/** 恢复：恢复的是「可用」，不是「未过期」；停用期间过期的仍需轮换 */
async function restore(row: ApiKeyView): Promise<void> {
    try {
        await client.adminRestoreKey(row.keyId as string);
        toast('ok', row.expired ? '已恢复，但这把 Key 已过期，还得轮换一次' : '已恢复');
        await load(true);
    } catch (e) {
        toast('err', '恢复失败：' + describeError(e));
    }
}

/** 彻底删除：只能删已停用的，哈希擦掉不可恢复 */
async function purge(row: ApiKeyView): Promise<void> {
    const ok = await confirmBox({
        title: `彻底删除「${row.name}」？`,
        message: '明文哈希会被擦掉，这把 Key 再也无法认证，也没有还原入口。',
        okText: '彻底删除',
        danger: true,
    });
    if (!ok) {
        return;
    }
    try {
        await client.adminPurgeKey(row.keyId as string);
        toast('ok', '已彻底删除');
        await load(true);
    } catch (e) {
        toast('err', '删除失败：' + describeError(e));
    }
}

/** 轮换：同主体换新明文，旧明文立刻失效；有效期与会话档位沿用原值 */
async function rotate(row: ApiKeyView): Promise<void> {
    const ok = await confirmBox({
        title: `轮换「${row.name}」？`,
        message: '会生成一把新明文，旧明文立即失效。用旧 Key 的客户端必须同步换成新的。',
        okText: '轮换',
        danger: true,
    });
    if (!ok) {
        return;
    }
    try {
        const result = await client.adminRotateKey(row.keyId as string);
        created.value = result;
        toast('ok', '已轮换，新明文只显示这一次');
        await load(true);
    } catch (e) {
        toast('err', '轮换失败：' + describeError(e));
    }
}

/** 只改会话档位：不换明文，调用方手里的 Key 继续能用 */
async function changeSession(row: ApiKeyView, value: 'SHORT' | 'LONG'): Promise<void> {
    try {
        await client.adminChangeKeySessionType(row.keyId as string, value);
        toast('ok', `已改为${value === 'LONG' ? '长' : '短'}会话`);
        await load(true);
    } catch (e) {
        toast('err', '改档位失败：' + describeError(e));
        await load(true);
    }
}

/** a-table 插槽里的 record 是 Record<string, any>，这里收口一次转型 */
function asKey(row: unknown): ApiKeyView {
    return row as ApiKeyView;
}

/** 状态文案与颜色：deleted > expired > status */
function statusOf(row: ApiKeyView): { text: string; color: string } {
    if (row.deleted || row.status === 2) {
        return { text: '已删除', color: 'default' };
    }
    if (row.status === 1) {
        return { text: '已停用', color: 'warning' };
    }
    if (row.expired) {
        return { text: '已过期', color: 'error' };
    }
    return { text: '正常', color: 'success' };
}

onMounted(() => {
    void load(false);
});
</script>

<template>
    <div class="page">
        <div class="page-head">
            <h2>密钥</h2>
            <a-tag color="blue">在用 {{ capability.activeCount }}/{{ capability.maxTotal || '不限' }}</a-tag>
            <a-tag v-if="!capability.dynamicEnabled" color="warning">动态签发已关闭</a-tag>
            <span class="page-spacer"></span>
            <a-button size="small" @click="load(true)">
                <template #icon><ReloadOutlined /></template>
                刷新
            </a-button>
        </div>

        <!-- 一次性明文：签发 / 轮换后才有内容 -->
        <a-alert
            v-if="created"
            type="success"
            show-icon
            class="block-gap"
            :message="'新密钥：' + created.name"
        >
            <template #description>
                <div class="secret-row">
                    <code class="secret">{{ created.key }}</code>
                    <a-button
                        size="small"
                        @click="copySecret(created.key)"
                    >
                        <template #icon><CopyOutlined /></template>
                        复制
                    </a-button>
                    <a-button size="small" type="primary" @click="created = null">我已保存</a-button>
                </div>
                <div class="hint" style="margin-top: 6px">
                    明文只显示这一次，关闭后服务端也拿不回来（库里存的是 SHA-256）。丢了只能轮换。
                    {{ created.notice }}
                </div>
            </template>
        </a-alert>

        <!-- 签发 -->
        <a-card size="small" class="block-gap" title="签发新密钥">
            <div class="toolbar">
                <a-input
                    v-model:value="form.name"
                    size="small"
                    placeholder="主体名，如 partner-a"
                    style="width: 200px"
                    :disabled="!capability.dynamicEnabled"
                />
                <a-select
                    v-model:value="form.sessionType"
                    size="small"
                    style="width: 190px"
                    :options="sessionOptions"
                    :disabled="!capability.dynamicEnabled"
                />
                <a-select
                    v-model:value="form.expiresInDays"
                    size="small"
                    style="width: 130px"
                    :options="expireOptions"
                    :disabled="!capability.dynamicEnabled"
                />
                <a-checkbox
                    v-model:checked="form.admin"
                    :disabled="!capability.dynamicEnabled || !capability.allowAdminGrant"
                >
                    管理员权限
                </a-checkbox>
                <a-input
                    v-model:value="form.remark"
                    size="small"
                    placeholder="备注（可选）"
                    style="width: 180px"
                    :disabled="!capability.dynamicEnabled"
                />
                <a-button
                    size="small"
                    type="primary"
                    :loading="creating"
                    :disabled="!capability.dynamicEnabled"
                    @click="create"
                >
                    <template #icon><KeyOutlined /></template>
                    签发
                </a-button>
            </div>
            <div class="hint">
                主体名全局唯一。会话档位决定这把 Key 换出的浏览器票据闲置多久失效：短会话适合日常操作，
                长会话适合值守（一直有请求就滑动续期）。
                <span v-if="!capability.allowAdminGrant">服务端未开放管理员授权，勾选框不可用。</span>
            </div>
        </a-card>

        <!-- 配置来源（只读） -->
        <a-card
            v-if="configKeys.length"
            size="small"
            class="block-gap"
            title="配置文件里的密钥（只读）"
        >
            <a-space wrap>
                <a-tag v-for="k in configKeys" :key="k.name" color="default">
                    {{ k.name }} · {{ k.keyPrefix }}
                    <template v-if="k.admin"> · 管理员</template>
                </a-tag>
            </a-space>
            <div class="hint" style="margin-top: 6px">
                这些来自 application.yml，停用要改配置并重启，界面上不给操作。
            </div>
        </a-card>

        <!-- 筛选 -->
        <div class="toolbar">
            <a-select
                v-model:value="filters.status"
                size="small"
                allow-clear
                placeholder="全部状态"
                style="width: 130px"
                :options="[
                    { value: 0, label: '正常' },
                    { value: 1, label: '已停用' },
                    { value: 2, label: '已删除' },
                ]"
            />
            <a-input
                v-model:value="filters.keyword"
                size="small"
                allow-clear
                placeholder="名称 / 前缀"
                style="width: 200px"
                @press-enter="search"
            />
            <a-button size="small" type="primary" @click="search">
                <template #icon><SearchOutlined /></template>
                查询
            </a-button>
            <a-button size="small" @click="resetFilter">重置</a-button>
            <span class="toolbar-spacer"></span>
            <span class="hint">共 {{ pageInfo?.total || 0 }} 把库内密钥</span>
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
                :locale="{ emptyText: '还没有动态密钥' }"
                row-key="keyId"
                size="middle"
                :scroll="{ x: 1240 }"
                @change="onPageChange"
            >
                <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'name'">
                        <b>{{ record.name }}</b>
                        <div v-if="record.remark" class="hint">{{ record.remark }}</div>
                    </template>
                    <template v-else-if="column.key === 'prefix'">
                        <code>{{ record.keyPrefix }}</code>
                    </template>
                    <template v-else-if="column.key === 'admin'">
                        <a-tag :color="record.admin ? 'gold' : 'default'" class="tight-tag">
                            {{ record.admin ? '管理员' : '普通' }}
                        </a-tag>
                    </template>
                    <template v-else-if="column.key === 'session'">
                        <a-select
                            v-if="record.revocable && !record.deleted"
                            :value="record.sessionType || 'SHORT'"
                            size="small"
                            style="width: 170px"
                            :options="sessionOptions"
                            @change="(v) => changeSession(asKey(record), v as 'SHORT' | 'LONG')"
                        />
                        <span v-else>{{ record.sessionType || '—' }}</span>
                    </template>
                    <template v-else-if="column.key === 'status'">
                        <a-tag :color="statusOf(asKey(record)).color">{{ statusOf(asKey(record)).text }}</a-tag>
                    </template>
                    <template v-else-if="column.key === 'expires'">
                        {{ record.expiresAt || '长期' }}
                    </template>
                    <template v-else-if="column.key === 'lastUsed'">
                        {{ record.lastUsedTime || '从未' }}
                    </template>
                    <template v-else-if="column.key === 'by'">
                        {{ record.createdBy || '—' }}
                    </template>
                    <template v-else-if="column.key === 'act'">
                        <a-space :size="4">
                            <a-button
                                v-if="record.revocable && record.status === 0 && !record.deleted"
                                size="small"
                                danger
                                @click="revoke(asKey(record))"
                            >
                                停用
                            </a-button>
                            <a-button
                                v-if="record.revocable && record.status === 1"
                                size="small"
                                @click="restore(asKey(record))"
                            >
                                恢复
                            </a-button>
                            <a-button
                                v-if="record.revocable && !record.deleted"
                                size="small"
                                @click="rotate(asKey(record))"
                            >
                                轮换
                            </a-button>
                            <a-button
                                v-if="record.revocable && record.status === 1"
                                size="small"
                                danger
                                @click="purge(asKey(record))"
                            >
                                删除
                            </a-button>
                        </a-space>
                    </template>
                </template>
            </a-table>
        </a-card>

        <div class="hint" style="margin-top: 10px">
            库里停用立即生效（认证每次都查库）；配置里的密钥只能改 yml 重启。
            停用之后可以恢复，要永久作废用「删除」（只能删已停用的）。
        </div>
    </div>
</template>

<style scoped>
/* 明文那一行：代码块可以横向滚，按钮不换行 */
.secret-row {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    margin-top: 4px;
}

.secret {
    padding: 4px 8px;
    border-radius: 4px;
    background: rgba(0, 0, 0, 0.04);
    word-break: break-all;
}
</style>
