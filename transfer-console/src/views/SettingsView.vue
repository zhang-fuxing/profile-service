<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { LogoutOutlined, ReloadOutlined } from '@ant-design/icons-vue';
import { client, describeError } from '@/lib/sdk';
import { bytes } from '@/lib/format';
import { logout, session } from '@/stores/session';
import { toast } from '@/lib/toast';
import { confirmBox } from '@/lib/confirm';
import type { QuotaSnapshot } from '@/lib/sdk';

const quota = ref<QuotaSnapshot | null>(null);
const loading = ref(false);

async function load(): Promise<void> {
    loading.value = true;
    try {
        quota.value = await client.quota();
    } catch (e) {
        toast('err', '读取配额失败：' + describeError(e));
    } finally {
        loading.value = false;
    }
}

function usagePercent(used: number, limit: number): number {
    if (!limit || limit <= 0) {
        return 0;
    }
    return Math.min(100, Math.round((used / limit) * 100));
}

async function doLogout(): Promise<void> {
    const ok = await confirmBox({
        title: '退出当前会话？',
        message: '退出后票据立即失效，需要重新填 Key。上传中的任务会失败，已传分片在服务端保留。',
        okText: '退出',
        danger: true,
    });
    if (ok) {
        await logout();
    }
}

onMounted(load);
</script>

<template>
    <div class="page">
        <div class="page-head">
            <h2>设置与配额</h2>
            <span class="page-spacer"></span>
            <a-button size="small" :loading="loading" @click="load">
                <template #icon><ReloadOutlined /></template>
                刷新
            </a-button>
        </div>

        <a-row :gutter="[12, 12]" class="block-gap">
            <a-col :xs="24" :sm="12" :lg="6">
                <a-card size="small">
                    <a-statistic title="当前主体" :value="session.principal || '—'" :value-style="{ fontSize: '15px' }" />
                    <div class="stat-note">
                        {{ session.admin ? '管理员' : '普通用户' }} · 票据剩余
                        {{ session.ttlSeconds > 0 ? session.ttlSeconds + ' 秒' : '未知' }}
                    </div>
                </a-card>
            </a-col>
            <a-col :xs="24" :sm="12" :lg="6">
                <a-card size="small">
                    <a-statistic title="本主体已用" :value="quota ? bytes(quota.subjectUsed) : '—'" />
                    <div class="stat-note">
                        {{ quota && quota.subjectLimit > 0 ? `上限 ${bytes(quota.subjectLimit)}` : '未设置上限' }}
                    </div>
                </a-card>
            </a-col>
            <a-col :xs="24" :sm="12" :lg="6">
                <a-card size="small">
                    <a-statistic title="全局已用" :value="quota ? bytes(quota.globalUsed) : '—'" />
                    <div class="stat-note">
                        {{ quota && quota.globalLimit > 0 ? `上限 ${bytes(quota.globalLimit)}` : '未设置上限' }}
                    </div>
                </a-card>
            </a-col>
            <a-col :xs="24" :sm="12" :lg="6">
                <a-card size="small">
                    <a-statistic
                        title="剩余可用"
                        :value="quota ? (quota.unlimited ? '不限' : bytes(quota.remainingBytes)) : '—'"
                    />
                    <div class="stat-note">已扣除预留 {{ quota ? bytes(quota.reservedBytes) : '—' }}</div>
                </a-card>
            </a-col>
        </a-row>

        <a-card size="small" title="磁盘水位" class="block-gap">
            <div v-if="!quota" class="hint">{{ loading ? '读取中…' : '暂无数据' }}</div>
            <div v-for="(disk, id) in quota?.disk || {}" :key="id" class="disk-row">
                <div class="disk-head">
                    <b>{{ id }}</b>
                    <span class="hint">
                        {{ bytes(disk.usableBytes) }} 可用 / {{ bytes(disk.totalBytes) }}
                    </span>
                    <a-tag :color="disk.level === 'OK' ? 'green' : 'orange'">{{ disk.level || '—' }}</a-tag>
                </div>
                <a-progress
                    :percent="usagePercent((disk.totalBytes || 0) - (disk.usableBytes || 0), disk.totalBytes || 0)"
                    size="small"
                    :status="disk.level === 'OK' ? 'normal' : 'exception'"
                />
            </div>
        </a-card>

        <a-card size="small" title="客户端信息">
            <a-typography-paragraph type="secondary">
                Vue 3 + Vite + Ant Design Vue 工程，按包名导入 JS SDK（<a-typography-text code>@kingshine/file-transfer-sdk</a-typography-text>，以 <a-typography-text code>web/vendor</a-typography-text> 里的压缩包安装）；
                请求走同源 <a-typography-text code>/api</a-typography-text>，开发期由 Vite 代理转发到后端。
            </a-typography-paragraph>
            <a-typography-paragraph type="secondary">
                票据是 HttpOnly Cookie，JS 读不到，也不需要读。
            </a-typography-paragraph>
            <a-button danger @click="doLogout">
                <template #icon><LogoutOutlined /></template>
                退出登录
            </a-button>
        </a-card>
    </div>
</template>
