<script setup lang="ts">
import { computed } from 'vue';
import type { TreeNode } from '@/lib/sdk';
import { browse, childrenOf, expand, isExpanded, open, removeDir } from '@/stores/browse';
import { confirmBox } from '@/lib/confirm';

/**
 * 树节点 key：根 id + 相对路径。
 *
 * <p>不同安全目录里可能出现同名路径（都是 ''），加根前缀才能保证 key 唯一；
 * 还原时按第一个 | 切开即可。</p>
 */
function keyOf(rootId: string, path: string): string {
    return `${rootId}|${path}`;
}

function decodeKey(key: string): { rootId: string; path: string } {
    const cut = key.indexOf('|');
    return { rootId: key.slice(0, cut), path: key.slice(cut + 1) };
}

interface TreeItem {
    key: string;
    title: string;
    raw?: TreeNode;
    subtitle?: string;
    isLeaf?: boolean;
    selectable?: boolean;
    children?: TreeItem[];
}

/** 递归生成子目录；已展开的空目录塞一个不可选的提示节点 */
function dirNodes(parent: string): TreeItem[] {
    return childrenOf(parent).map((node) => {
        const expanded = isExpanded(node.relPath);
        const kids = expanded ? dirNodes(node.relPath) : undefined;
        return {
            key: keyOf(browse.rootId, node.relPath),
            title: node.name,
            raw: node,
            isLeaf: false,
            children: expanded
                ? kids && kids.length
                    ? kids
                    : [{ key: `${keyOf(browse.rootId, node.relPath)}|empty`, title: '（空目录）', isLeaf: true, selectable: false }]
                : undefined,
        };
    });
}

const treeData = computed<TreeItem[]>(() => {
    return browse.roots.map((root) => {
        const current = root.id === browse.rootId;
        const expanded = current && isExpanded('');
        const kids = expanded ? dirNodes('') : undefined;
        return {
            key: keyOf(root.id, ''),
            title: root.name,
            subtitle: root.id,
            isLeaf: false,
            children: expanded
                ? kids && kids.length
                    ? kids
                    : [{ key: `${keyOf(root.id, '')}|empty`, title: '（空目录）', isLeaf: true, selectable: false }]
                : undefined,
        };
    });
});

/** 当前树里真实存在的 key 集合。
 *
 * <p>a-tree 的受控 expandedKeys / selectedKeys 如果带着树里还不存在的 key，
 * 内部 keyEntities[key] 会是 undefined，watcher 会抛 "Cannot read properties of undefined"。
 * 换根目录、懒加载过程中都可能短暂出现这种不一致，所以下发给组件的 key 先过一遍白名单。</p> */
const liveKeys = computed(() => {
    const set = new Set<string>();
    const walk = (items: TreeItem[]): void => {
        items.forEach((item) => {
            set.add(item.key);
            if (item.children) {
                walk(item.children);
            }
        });
    };
    walk(treeData.value);
    return set;
});

/** 树的身份：根目录、当前路径、展开集合一变就整棵重建。
 *
 * <p>a-tree 内部用 keyEntities 维护节点，treeData 和 expandedKeys 分两次更新时，
 * 它会在中间状态里拿着新 key 查旧实体，抛 "Cannot read properties of undefined"。
 * 直接重建实例可以把这中间状态抹掉，节点数量很小，重建没有感知。</p> */
const treeVersion = computed(
    () => `${browse.rootId}|${browse.path}|${Array.from(browse.expanded).sort().join(',')}`,
);

const selectedKeys = computed(() => [keyOf(browse.rootId, browse.path)].filter((k) => liveKeys.value.has(k)));
const expandedKeys = computed(() =>
    Array.from(browse.expanded)
        .map((p) => keyOf(browse.rootId, p))
        .filter((k) => liveKeys.value.has(k)),
);

/** 点节点就是进入这个目录（和列表联动），不只是选中 */
async function onSelect(_keys: unknown, info: { node: { key: string | number } }): Promise<void> {
    const { rootId, path } = decodeKey(String(info.node.key));
    await open(rootId, path);
}

async function onExpand(_keys: unknown, info: { expanded: boolean; node: { key: string | number } }): Promise<void> {
    const { rootId, path } = decodeKey(String(info.node.key));
    if (rootId !== browse.rootId) {
        // 展开另一个安全目录：先切过去，树和列表才一致
        await open(rootId, '');
        return;
    }
    if (!info.expanded) {
        browse.expanded.delete(path);
        return;
    }
    // fresh=false：有缓存就只标记展开，不发请求
    await expand(path, !browse.children[path]);
}

async function onDelete(node: TreeNode): Promise<void> {
    const ok = await confirmBox({
        title: '删除这个目录？',
        message: `只有空目录能删除，目录里还有文件或子目录时服务端会拒绝。\n${node.relPath}`,
        okText: '删除目录',
        cancelText: '保留',
        danger: true,
    });
    if (ok) {
        await removeDir(node);
    }
}
</script>

<template>
    <div class="tree-pane">
        <a-tree
            v-if="treeData.length"
            :key="treeVersion"
            :tree-data="treeData"
            :selected-keys="selectedKeys"
            :expanded-keys="expandedKeys"
            block-node
            :show-line="false"
            @select="onSelect"
            @expand="onExpand"
        >
            <template #title="data">
                <span class="tname" :title="data.raw ? data.raw.relPath : data.subtitle">{{ data.title }}</span>
                <span v-if="data.subtitle" class="tid">{{ data.subtitle }}</span>
                <span v-if="data.raw" class="tdel" title="删除空目录" @click.stop="onDelete(data.raw)">×</span>
            </template>
        </a-tree>
        <a-empty v-else description="还没有可用的安全目录" />
    </div>
</template>
