/**
 * 登录后的主工作台。
 *
 * 之所以单独拆一个组件，而不是把页签写在 App.vue 里：
 * App.vue 的整棵树都是 a-config-provider 的插槽内容，antd 会把插槽当稳定值传下去，
 * 导致「菜单高亮和标题变了，内容区还是上一页」。
 * 把 tab 放进这个组件，切换页签时触发的是自己的渲染，不再依赖父组件的补丁过程。
 */
<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, type Component } from 'vue';
import {
    AuditOutlined,
    CloudUploadOutlined,
    DeleteOutlined,
    FolderOutlined,
    HistoryOutlined,
    KeyOutlined,
    SettingOutlined,
    TableOutlined,
} from '@ant-design/icons-vue';
import FilesView from '@/views/FilesView.vue';
import TransfersView from '@/views/TransfersView.vue';
import RecycleView from '@/views/RecycleView.vue';
import SettingsView from '@/views/SettingsView.vue';
import SessionsView from '@/views/SessionsView.vue';
import RecordsView from '@/views/RecordsView.vue';
import AuditsView from '@/views/AuditsView.vue';
import KeysView from '@/views/KeysView.vue';
import UploadQueue from '@/components/UploadQueue.vue';
import { browse } from '@/stores/browse';
import { client } from '@/lib/sdk';
import { QUOTA_CHANGED } from '@/lib/events';
import { bytes } from '@/lib/format';
import { activeCount, pendingCount, queue } from '@/stores/queue';
import { session } from '@/stores/session';

type Tab =
    | 'files'
    | 'transfers'
    | 'recycle'
    | 'sessions'
    | 'records'
    | 'audits'
    | 'keys'
    | 'settings';

const TAB_TITLES: Record<Tab, string> = {
    files: '文件',
    transfers: '传输',
    recycle: '回收站',
    sessions: '上传会话',
    records: '文件记录',
    audits: '审计日志',
    keys: '密钥',
    settings: '设置与配额',
};

/** 页签 → 视图组件。用动态组件切换，避免手写 v-if 链被布局容器优化掉。 */
const TAB_VIEWS: Record<Tab, Component> = {
    files: FilesView,
    transfers: TransfersView,
    recycle: RecycleView,
    sessions: SessionsView,
    records: RecordsView,
    audits: AuditsView,
    keys: KeysView,
    settings: SettingsView,
};

const tab = ref<Tab>('files');

interface MenuItem {
    key: Tab;
    label: string;
    icon: Component;
    /** 只有管理员能看到：对应的接口都要求 admin，普通主体点进去只会拿到 40302 */
    adminOnly?: boolean;
}

/** 侧栏导航项。图标组件直接放进来，模板里用 <component :is> 渲染。 */
const MENU: readonly MenuItem[] = [
    { key: 'files', label: '文件', icon: FolderOutlined },
    { key: 'transfers', label: '传输', icon: CloudUploadOutlined },
    { key: 'recycle', label: '回收站', icon: DeleteOutlined },
    { key: 'sessions', label: '上传会话', icon: HistoryOutlined, adminOnly: true },
    { key: 'records', label: '文件记录', icon: TableOutlined, adminOnly: true },
    { key: 'audits', label: '审计日志', icon: AuditOutlined, adminOnly: true },
    { key: 'keys', label: '密钥', icon: KeyOutlined, adminOnly: true },
    { key: 'settings', label: '设置', icon: SettingOutlined },
];

/** 按当前身份过滤：非管理员看不到那四个管理页 */
const menu = computed(() => MENU.filter((item) => !item.adminOnly || session.admin));
const quota = ref<{ globalUsed: number; globalLimit: number; unlimited: boolean } | null>(null);

const title = computed(() => TAB_TITLES[tab.value]);
const queueBadge = computed(() => pendingCount() + activeCount());
const quotaPercent = computed(() => {
    if (!quota.value || quota.value.globalLimit <= 0) {
        return 0;
    }
    return Math.min(100, Math.round((quota.value.globalUsed / quota.value.globalLimit) * 100));
});

async function loadQuota(): Promise<void> {
    try {
        const q = await client.quota();
        quota.value = { globalUsed: q.globalUsed, globalLimit: q.globalLimit, unlimited: q.unlimited };
    } catch {
        quota.value = null;
    }
}

// 配额条只在挂载时取一次：删除文件、清理失效记录都会改账本，做完那件事的页面负责喊一声，
// 这里收到通知再重新拉，省得每个写操作都往侧栏里塞一份刷新逻辑。
onMounted(() => {
    void loadQuota();
    window.addEventListener(QUOTA_CHANGED, loadQuota);
});
onUnmounted(() => window.removeEventListener(QUOTA_CHANGED, loadQuota));
</script>

<template>
    <div class="shell">
        <aside class="sider">
            <div class="brand">
                <div class="brand-mark">📦</div>
                <div>
                    <div class="brand-name">文件传输</div>
                    <div class="brand-sub">工作台 · v1</div>
                </div>
            </div>

            <!-- 侧栏导航自己写按钮，不用 a-menu：
                 antd 4.2.6 的 a-menu 只要传了 selectedKeys（受控或 default），
                 内部补丁就会读到 component 已置空的旧 vnode，抛 "Cannot read properties of null"，
                 补丁一中断，内容区就停在上一页（标题和高亮都变了、页面没动）。
                 导航只有 4 项，自己写反而更好接手。 -->
            <nav class="nav">
                <button
                    v-for="item in menu"
                    :key="item.key"
                    type="button"
                    class="nav-item"
                    :class="{ active: tab === item.key }"
                    @click="tab = item.key"
                >
                    <component :is="item.icon" class="nav-icon" />
                    <span>{{ item.label }}</span>
                    <a-badge
                        v-if="item.key === 'transfers' && queueBadge"
                        :count="queueBadge"
                        :overflow-count="99"
                        class="nav-badge"
                    />
                </button>
            </nav>

            <div class="sider-foot">
                <div class="subject">
                    <a-badge status="success" />
                    <b>{{ session.principal }}</b>
                </div>
                <div class="subject-sub">
                    {{ session.admin ? '管理员' : '普通用户' }}
                </div>
                <div v-if="quota" class="quota-block">
                    <div class="quota-row">
                        <span>全局已用</span>
                        <b>{{ bytes(quota.globalUsed) }}</b>
                    </div>
                    <a-progress
                        :percent="quota.unlimited ? 100 : quotaPercent"
                        :show-info="false"
                        size="small"
                        :status="quota.unlimited ? 'normal' : quotaPercent >= 90 ? 'exception' : 'normal'"
                        :stroke-color="quota.unlimited ? '#3f4a5a' : undefined"
                    />
                    <div class="subject-sub">
                        {{ quota.unlimited ? '未设置上限' : '上限 ' + bytes(quota.globalLimit) }}
                    </div>
                </div>
            </div>
        </aside>

        <div class="main">
            <header class="header">
                <strong class="header-title">{{ title }}</strong>
                <span class="header-path">
                    {{ browse.roots.find((r) => r.id === browse.rootId)?.name || '' }}
                    <span v-if="tab === 'files' && browse.path">/ {{ browse.path }}</span>
                </span>
                <span class="header-spacer"></span>
                <a-tag :color="queue.running ? 'processing' : 'default'">
                    {{ queue.running ? '传输中' : '空闲' }}
                </a-tag>
            </header>

            <main class="content">
                <component :is="TAB_VIEWS[tab]" :key="tab" />
            </main>
        </div>

        <UploadQueue v-if="tab === 'files' || tab === 'transfers'" />
    </div>
</template>


