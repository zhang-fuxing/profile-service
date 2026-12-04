<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { FolderAddOutlined, ReloadOutlined, UploadOutlined } from '@ant-design/icons-vue';
import DirTree from '@/components/DirTree.vue';
import FileTable from '@/components/FileTable.vue';
import { browse, createDir, crumbs, open, refresh, removeSelected, visibleEntries } from '@/stores/browse';
import { enqueue } from '@/stores/queue';
import { confirmBox } from '@/lib/confirm';

const fileInput = ref<HTMLInputElement | null>(null);
const dirInput = ref<HTMLInputElement | null>(null);
const dragging = ref(false);
const showNew = ref(false);
const newName = ref('');
const creating = ref(false);

const selectedCount = computed(() => browse.selected.size);
const trail = computed(() => crumbs());

onMounted(() => {
    // webkitdirectory 不在标准属性表里，写在模板上会被 TS 模板检查拦，这里用 DOM 设
    if (dirInput.value) {
        dirInput.value.setAttribute('webkitdirectory', '');
    }
});

async function doCreate(): Promise<void> {
    if (creating.value) {
        return;
    }
    const name = newName.value.trim();
    if (!name) {
        return;
    }
    creating.value = true;
    try {
        const ok = await createDir(name);
        if (ok) {
            newName.value = '';
            showNew.value = false;
        }
    } finally {
        creating.value = false;
    }
}

function pickFiles(): void {
    fileInput.value?.click();
}

function pickFolder(): void {
    dirInput.value?.click();
}

function onFilesPicked(event: Event): void {
    const input = event.target as HTMLInputElement;
    const files = Array.from(input.files || []);
    if (files.length) {
        enqueue(files, browse.path);
    }
    // 复位，否则同一个文件选第二次不会触发 change
    input.value = '';
}

function onDragOver(event: DragEvent): void {
    event.preventDefault();
    dragging.value = true;
}

function onDragLeave(event: DragEvent): void {
    if (event.relatedTarget === null) {
        dragging.value = false;
    }
}

function onDrop(event: DragEvent): void {
    event.preventDefault();
    dragging.value = false;
    const files = Array.from(event.dataTransfer?.files || []);
    if (files.length) {
        enqueue(files, browse.path);
    }
}

function onOpenDir(path: string): void {
    void open(browse.rootId, path);
}

async function batchDelete(): Promise<void> {
    const ok = await confirmBox({
        title: `删除选中的 ${selectedCount.value} 个文件？`,
        message: '删除后进回收站，可以恢复。目录不会跟着删。',
        okText: '删除',
        danger: true,
    });
    if (ok) {
        await removeSelected();
    }
}
</script>

<template>
    <div class="files-page" @dragover="onDragOver" @dragleave="onDragLeave" @drop="onDrop">
        <a-card class="tree-card" size="small" :bordered="false">
            <template #title>
                <span class="card-title">安全目录</span>
                <a-tag class="card-count">{{ browse.roots.length }}</a-tag>
            </template>
            <DirTree />
        </a-card>

        <a-card class="list-card" :bordered="false">
            <div class="toolbar">
                <a-breadcrumb class="crumbs">
                    <a-breadcrumb-item v-for="(c, i) in trail" :key="c.path">
                        <a v-if="i < trail.length - 1" @click="open(browse.rootId, c.path)">{{ c.name }}</a>
                        <span v-else>{{ c.name }}</span>
                    </a-breadcrumb-item>
                </a-breadcrumb>
                <span class="hint">{{ browse.entries.length }} 项</span>
                <span class="toolbar-spacer"></span>
                <a-input v-model:value="browse.keyword" allow-clear placeholder="过滤当前目录" class="filter" />
                <a-space :size="8">
                    <a-button @click="showNew = true">
                        <template #icon><FolderAddOutlined /></template>
                        新建目录
                    </a-button>
                    <a-button @click="pickFolder">
                        <template #icon><UploadOutlined /></template>
                        上传文件夹
                    </a-button>
                    <a-button type="primary" @click="pickFiles">
                        <template #icon><UploadOutlined /></template>
                        上传文件
                    </a-button>
                    <a-button title="刷新当前目录" @click="refresh()">
                        <template #icon><ReloadOutlined /></template>
                    </a-button>
                </a-space>
            </div>

            <div v-if="selectedCount" class="toolbar bulk">
                <a-tag color="blue">已选 {{ selectedCount }} 项</a-tag>
                <a-button size="small" danger @click="batchDelete">删除选中</a-button>
                <a-button size="small" type="link" @click="browse.selected.clear()">取消选择</a-button>
            </div>

            <FileTable :entries="visibleEntries()" :loading="browse.loading" @open-dir="onOpenDir" />
        </a-card>

        <div v-if="dragging" class="drop-mask">
            <div class="drop-inner">
                <UploadOutlined style="font-size: 28px" />
                <div>松手就传到 /{{ browse.path || browse.rootId }}</div>
            </div>
        </div>

        <input ref="fileInput" type="file" multiple hidden @change="onFilesPicked" />
        <input ref="dirInput" type="file" multiple hidden @change="onFilesPicked" />

        <a-modal
            v-model:open="showNew"
            title="新建目录"
            ok-text="创建"
            :confirm-loading="creating"
            :mask-closable="false"
            centered
            @ok="doCreate"
        >
            <a-input v-model:value="newName" placeholder="目录名，支持 a/b 多级" @press-enter="doCreate" />
        </a-modal>
    </div>
</template>
