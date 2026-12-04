<script setup lang="ts">
import { computed } from 'vue';
import { DeleteOutlined, DownloadOutlined, LinkOutlined } from '@ant-design/icons-vue';
import type { TreeNode } from '@/lib/sdk';
import { bytes, iconOf } from '@/lib/format';
import {
    browse,
    copyLink,
    download,
    removeDir,
    removeOne,
    selectAll,
    toggleSelect,
} from '@/stores/browse';
import { confirmBox } from '@/lib/confirm';

defineProps<{ entries: TreeNode[]; loading: boolean }>();
const emit = defineEmits<{ (e: 'open-dir', path: string): void }>();

/**
 * 列定义：名称/大小/时间/操作。
 *
 * <p>只有 key 在 bodyCell 里按行渲染，dataIndex 留着是为了让 a-table
 * 自己能做排序、省略号这些通用处理。</p>
 */
const columns = [
    { title: '名称', key: 'name', dataIndex: 'name', ellipsis: true },
    { title: '大小', key: 'size', width: 120, align: 'right' as const },
    { title: '修改时间', key: 'time', width: 190 },
    { title: '操作', key: 'act', width: 240, align: 'right' as const },
];

const emptyText = '这个目录是空的，拖文件进来就能传';

/**
 * 多选：目录不能批量删（服务端只删空目录），所以没有 fileId 的行直接禁用勾选。
 */
const rowSelection = computed(() => ({
    selectedRowKeys: Array.from(browse.selected),
    getCheckboxProps: (record: TreeNode) => ({ disabled: !record.fileId }),
    onSelect: (record: TreeNode) => {
        if (record.fileId) {
            toggleSelect(record.fileId);
        }
    },
    onSelectAll: (selected: boolean) => selectAll(selected),
}));

/** 点目录行就进入目录；点文件行不做跳转，避免误触 */
function customRow(record: TreeNode) {
    return {
        style: record.directory ? { cursor: 'pointer' } : {},
        onClick: () => {
            if (record.directory) {
                emit('open-dir', record.relPath);
            }
        },
    };
}

/**
 * a-table 的 bodyCell 插槽把 record 声明成 Record<string, any>，
 * 这里统一收口一次转型，业务函数仍按 TreeNode 写，别让 any 扩散出去。
 */
type RowRecord = Record<string, unknown>;

function toNode(row: RowRecord): TreeNode {
    return row as unknown as TreeNode;
}

async function onDeleteFile(row: RowRecord): Promise<void> {
    const entry = toNode(row);
    const ok = await confirmBox({
        title: '删除这个文件？',
        message: `${entry.relPath}\n删除后进回收站，可以恢复；要彻底抹掉请去回收站再删一次。`,
        okText: '删除',
        danger: true,
    });
    if (ok && entry.fileId) {
        await removeOne(entry.fileId);
    }
}

async function onDeleteDir(row: RowRecord): Promise<void> {
    const entry = toNode(row);
    const ok = await confirmBox({
        title: '删除这个目录？',
        message: `只有空目录能删除，非空会被服务端拒绝。\n${entry.relPath}`,
        okText: '删除目录',
        cancelText: '保留',
        danger: true,
    });
    if (ok) {
        await removeDir(entry);
    }
}
</script>

<template>
    <a-table
        :columns="columns"
        :data-source="entries"
        :loading="loading"
        :pagination="false"
        :row-selection="rowSelection"
        :custom-row="customRow"
        :locale="{ emptyText }"
        row-key="relPath"
        size="middle"
    >
        <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'name'">
                <div class="fname">
                    <span class="ico">{{ iconOf(record.name, record.directory) }}</span>
                    <a v-if="record.directory" class="dir-link" :title="'进入 ' + record.relPath">
                        {{ record.name }}
                    </a>
                    <span v-else class="name">{{ record.name }}</span>
                    <a-tag v-if="!record.directory && !record.fileId" color="orange" class="tight-tag">未登记</a-tag>
                </div>
            </template>

            <template v-else-if="column.key === 'size'">
                {{ record.directory ? '—' : bytes(record.size) }}
            </template>

            <template v-else-if="column.key === 'time'">
                {{ record.lastModified || '—' }}
            </template>

            <template v-else-if="column.key === 'act'">
                <a-space :size="4">
                    <template v-if="record.directory">
                        <a-button type="link" size="small" danger @click.stop="onDeleteDir(record)">删除目录</a-button>
                    </template>
                    <template v-else-if="record.fileId">
                        <!-- 用原生 title 而不是 a-tooltip：Table 的 bodyCell 在渲染函数外被调用，Tooltip 会一直告警 -->
                        <a-button size="small" type="text" title="下载" @click.stop="download(toNode(record))">
                            <template #icon><DownloadOutlined /></template>
                        </a-button>
                        <a-button size="small" type="text" title="复制 1 小时有效的下载链接" @click.stop="copyLink(toNode(record))">
                            <template #icon><LinkOutlined /></template>
                        </a-button>
                        <a-button size="small" type="text" danger title="删除（进回收站）" @click.stop="onDeleteFile(record)">
                            <template #icon><DeleteOutlined /></template>
                        </a-button>
                    </template>
                    <span v-else class="hint">磁盘上有、记录里没有</span>
                </a-space>
            </template>
        </template>
    </a-table>
</template>
