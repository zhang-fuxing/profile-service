<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { DeleteOutlined, ReloadOutlined, UndoOutlined } from '@ant-design/icons-vue';
import { client, describeError } from '@/lib/sdk';
import { bytes, iconOf } from '@/lib/format';
import { toast } from '@/lib/toast';
import { confirmBox } from '@/lib/confirm';
import { refresh } from '@/stores/browse';

interface RecycleItem {
    fileId: string;
    rootId: string;
    relPath: string;
    originalName: string;
    size: number;
    createTime: string;
    deleteTime: string | null;
}

const items = ref<RecycleItem[]>([]);
const loading = ref(false);

const columns = [
    { title: '文件', key: 'name', ellipsis: true },
    { title: '大小', key: 'size', width: 120, align: 'right' as const },
    { title: '删除时间', key: 'time', width: 200 },
    { title: '操作', key: 'act', width: 180, align: 'right' as const },
];

async function load(): Promise<void> {
    loading.value = true;
    try {
        items.value = (await client.recycle()) as RecycleItem[];
    } catch (e) {
        toast('err', '读取回收站失败：' + describeError(e));
    } finally {
        loading.value = false;
    }
}

/** a-table 插槽里的 record 是 Record<string, any>，这里收口一次转型 */
type RowRecord = Record<string, unknown>;

function toItem(row: RowRecord): RecycleItem {
    return row as unknown as RecycleItem;
}

async function restore(row: RowRecord): Promise<void> {
    const item = toItem(row);
    try {
        await client.restore(item.fileId);
        toast('ok', '已恢复：' + item.relPath);
        await load();
        await refresh();
    } catch (e) {
        toast('err', '恢复失败：' + describeError(e));
    }
}

async function purge(row: RowRecord): Promise<void> {
    const item = toItem(row);
    const ok = await confirmBox({
        title: '彻底删除这个文件？',
        message: `${item.relPath}\n记录和磁盘文件都会抹掉，不可恢复。`,
        okText: '彻底删除',
        danger: true,
    });
    if (!ok) {
        return;
    }
    try {
        await client.purge(item.fileId);
        toast('ok', '已彻底删除：' + item.relPath);
        await load();
    } catch (e) {
        toast('err', '彻底删除失败：' + describeError(e));
    }
}

async function clearAll(): Promise<void> {
    if (!items.value.length) {
        return;
    }
    const ok = await confirmBox({
        title: `清空回收站（${items.value.length} 项）？`,
        message: '所有回收站里的文件和记录都会被物理删除，不可恢复。',
        okText: '清空',
        danger: true,
    });
    if (!ok) {
        return;
    }
    try {
        const r = await client.clearRecycle();
        toast('ok', `已清空：删除 ${r.deleted} 项${r.failed ? `，失败 ${r.failed} 项` : ''}`);
        await load();
    } catch (e) {
        toast('err', '清空失败：' + describeError(e));
    }
}

onMounted(load);
</script>

<template>
    <div class="page">
        <div class="page-head">
            <h2>回收站</h2>
            <a-tag>{{ items.length }} 项</a-tag>
            <span class="page-spacer"></span>
            <a-button size="small" @click="load">
                <template #icon><ReloadOutlined /></template>
                刷新
            </a-button>
            <a-button size="small" danger :disabled="!items.length" @click="clearAll">
                <template #icon><DeleteOutlined /></template>
                清空回收站
            </a-button>
        </div>

        <a-card size="small">
            <a-table
                :columns="columns"
                :data-source="items"
                :loading="loading"
                :pagination="false"
                :locale="{ emptyText: '回收站是空的' }"
                row-key="fileId"
                size="middle"
            >
                <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'name'">
                        <div class="fname">
                            <span class="ico">{{ iconOf(record.originalName, false) }}</span>
                            <span class="name">{{ record.originalName }}</span>
                            <span class="sub">{{ record.rootId }} / {{ record.relPath }}</span>
                        </div>
                    </template>
                    <template v-else-if="column.key === 'size'">
                        {{ bytes(record.size) }}
                    </template>
                    <template v-else-if="column.key === 'time'">
                        {{ record.deleteTime || record.createTime }}
                    </template>
                    <template v-else-if="column.key === 'act'">
                        <a-space :size="4">
                            <a-button size="small" @click="restore(record)">
                                <template #icon><UndoOutlined /></template>
                                恢复
                            </a-button>
                            <a-button size="small" danger @click="purge(record)">彻底删除</a-button>
                        </a-space>
                    </template>
                </template>
            </a-table>
        </a-card>
    </div>
</template>
