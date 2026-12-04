import { reactive } from 'vue';
import { client, describeError } from '@/lib/sdk';
import { toast } from '@/lib/toast';
import { baseName, joinPath, parentOf } from '@/lib/format';
import type { TreeNode } from '@/lib/sdk';

export interface RootInfo {
    id: string;
    name: string;
    allowedExt: string[];
}

/**
 * 浏览状态：当前根、当前路径、列表数据、目录树缓存。
 *
 * <p>树是懒加载的，children 按「相对根的路径」缓存；换根时整份清掉，
 * 免得把 A 根的子目录挂到 B 根下面。</p>
 */
export const browse = reactive({
    roots: [] as RootInfo[],
    rootId: '',
    path: '',
    entries: [] as TreeNode[],
    children: {} as Record<string, TreeNode[]>,
    expanded: new Set<string>(),
    selected: new Set<string>(),
    loading: false,
    keyword: '',
});

export function rootName(id: string): string {
    const hit = browse.roots.find((r) => r.id === id);
    return hit ? hit.name : id;
}

export function rootLabel(): string {
    return rootName(browse.rootId || '') || '全部';
}

/** 面包屑：根 + 每一级，最后一级是当前位置 */
export function crumbs(): Array<{ name: string; path: string }> {
    const out = [{ name: rootLabel(), path: '' }];
    let acc = '';
    for (const part of browse.path.split('/').filter(Boolean)) {
        acc = acc ? `${acc}/${part}` : part;
        out.push({ name: part, path: acc });
    }
    return out;
}

/** 当前列表按关键词过滤（本地过滤，避免每敲一个字符打一次接口） */
export function visibleEntries(): TreeNode[] {
    const kw = browse.keyword.trim().toLowerCase();
    const list = kw
        ? browse.entries.filter((e) => e.name.toLowerCase().includes(kw))
        : browse.entries;
    // 目录在前，文件在后；同类按名字
    return [...list].sort((a, b) => {
        if (a.directory !== b.directory) {
            return a.directory ? -1 : 1;
        }
        return a.name.localeCompare(b.name, 'zh-CN');
    });
}

export function ancestors(path: string): string[] {
    const parts = path.split('/').filter(Boolean);
    const out = [''];
    let acc = '';
    for (const part of parts) {
        acc = acc ? `${acc}/${part}` : part;
        out.push(acc);
    }
    return out;
}

export async function loadRoots(): Promise<void> {
    try {
        browse.roots = await client.roots();
    } catch (e) {
        toast('err', '读取安全目录失败：' + describeError(e));
        return;
    }
    if (!browse.roots.length) {
        return;
    }
    const keep = browse.roots.some((r) => r.id === browse.rootId);
    await open(keep ? browse.rootId : browse.roots[0].id, keep ? browse.path : '');
}

/**
 * 只保证 roots 列表可用，不改变当前浏览位置。
 *
 * <p>管理页（会话 / 记录）的目录下拉需要这份列表，但它们不该因为「打开了一个下拉」
 * 就把文件页的当前目录和树重置掉——所以不能用 {@link loadRoots}。</p>
 */
export async function ensureRoots(): Promise<void> {
    if (browse.roots.length) {
        return;
    }
    try {
        browse.roots = await client.roots();
    } catch {
        // 读不到就留空下拉，管理页的其他功能不依赖它
    }
}

/** 切根 / 进目录：同一个入口，保证树高亮和列表永远一致 */
export async function open(rootId: string, path: string): Promise<void> {
    if (rootId !== browse.rootId) {
        browse.rootId = rootId;
        browse.children = {};
        browse.expanded = new Set<string>();
    }
    browse.path = path;
    browse.selected.clear();
    browse.keyword = '';
    await refresh();
    for (const dir of ancestors(path)) {
        await expand(dir, false);
    }
}

export async function refresh(): Promise<void> {
    if (!browse.rootId) {
        browse.entries = [];
        return;
    }
    browse.loading = true;
    try {
        browse.entries = await client.tree(browse.rootId, browse.path);
        // 列表里没有的选中项要清掉，否则批量删除会带上已经不存在的东西
        const alive = new Set(browse.entries.filter((e) => e.fileId).map((e) => e.fileId as string));
        for (const id of Array.from(browse.selected)) {
            if (!alive.has(id)) {
                browse.selected.delete(id);
            }
        }
        // 树里只放目录：列表里文件也在这份 entries 里，不过滤会把文件渲染成可展开的目录
        browse.children[browse.path] = browse.entries.filter((n) => n.directory);
    } catch (e) {
        toast('err', '读取目录失败：' + describeError(e));
    } finally {
        browse.loading = false;
    }
}

/** 展开某个目录（懒加载一次），fresh=true 强制重读 */
export async function expand(path: string, fresh = true): Promise<void> {
    if (!browse.rootId) {
        return;
    }
    if (!fresh && browse.children[path]) {
        browse.expanded.add(path);
        return;
    }
    try {
        const nodes = await client.tree(browse.rootId, path);
        browse.children[path] = nodes.filter((n) => n.directory);
        browse.expanded.add(path);
    } catch (e) {
        toast('err', '展开目录失败：' + describeError(e));
    }
}

export async function toggle(path: string): Promise<void> {
    if (browse.expanded.has(path)) {
        browse.expanded.delete(path);
        return;
    }
    await expand(path, !browse.children[path]);
}

export function childrenOf(path: string): TreeNode[] {
    const list = browse.children[path] || [];
    return [...list].sort((a, b) => a.name.localeCompare(b.name, 'zh-CN'));
}

export function isExpanded(path: string): boolean {
    return browse.expanded.has(path);
}

export async function createDir(name: string): Promise<boolean> {
    const target = name.trim();
    if (!target) {
        return false;
    }
    try {
        const created = await client.mkdir(browse.rootId, joinPath(browse.path, target));
        toast('ok', '目录已创建：' + created);
        await refresh();
        await expand(browse.path, true);
        return true;
    } catch (e) {
        toast('err', '创建目录失败：' + describeError(e));
        return false;
    }
}

/** 只删空目录：非空由服务端拒绝，前端不重复判断 */
export async function removeDir(node: TreeNode): Promise<void> {
    try {
        await client.removeDir(browse.rootId, node.relPath);
        toast('ok', '已删除目录：' + node.relPath);
        delete browse.children[node.relPath];
        browse.expanded.delete(node.relPath);
        const parent = parentOf(node.relPath);
        if (browse.path === node.relPath || browse.path.startsWith(node.relPath + '/')) {
            browse.path = parent;
        }
        await refresh();
        if (browse.children[parent]) {
            browse.children[parent] = browse.children[parent].filter((n) => n.relPath !== node.relPath);
        }
        if (browse.expanded.has(parent)) {
            await expand(parent, true);
        }
    } catch (e) {
        toast('err', '删除目录失败：' + describeError(e));
    }
}

/** 单个文件逻辑删除（进回收站） */
export async function removeOne(fileId: string): Promise<void> {
    try {
        await client.remove(fileId);
        toast('ok', '已删除，可在回收站恢复');
        browse.selected.delete(fileId);
        await refresh();
    } catch (e) {
        toast('err', '删除失败：' + describeError(e));
    }
}

/** 批量逻辑删除（进回收站）：目录不能这么删，只挑有 fileId 的 */
export async function removeSelected(): Promise<void> {
    const ids = Array.from(browse.selected);
    if (!ids.length) {
        return;
    }
    try {
        const r = await client.removeBatch(ids);
        toast('ok', `已删除 ${r.deleted} 个文件${r.notFound ? `，${r.notFound} 个未找到` : ''}`);
        browse.selected.clear();
        await refresh();
        await expand(browse.path, true);
    } catch (e) {
        toast('err', '删除失败：' + describeError(e));
    }
}

export function toggleSelect(fileId: string): void {
    if (browse.selected.has(fileId)) {
        browse.selected.delete(fileId);
    } else {
        browse.selected.add(fileId);
    }
}

export function selectAll(on: boolean): void {
    browse.selected.clear();
    if (on) {
        for (const e of visibleEntries()) {
            if (e.fileId) {
                browse.selected.add(e.fileId);
            }
        }
    }
}

/**
 * 下载：签一条带签名的下载链接，交给浏览器的原生下载。
 *
 * <p>不能像以前那样把响应读成 Blob 再点 a[download]：`response.arrayBuffer()` 要求整个文件
 * 先进内存，4 GB 的 iso 会直接撞上浏览器的缓冲区上限（RangeError / 直接崩标签页），
 * 表现就是「点了没反应，过一会儿报错」。</p>
 *
 * <p>签名链接是站内路径且支持 Range，浏览器拿到之后按流写盘，几百 GB 也只占一块缓冲区，
 * 还能在下载栏里暂停、续传。签名只在建立连接时校验一次，链接有效期不影响已经在传的流。</p>
 */
export async function download(node: TreeNode): Promise<void> {
    if (!node.fileId) {
        toast('err', '这个文件没有登记记录，服务端签不出下载链接');
        return;
    }
    try {
        const info = await client.link(node.fileId, 3600);
        const url = /^https?:\/\//i.test(info.url) ? info.url : location.origin + info.url;
        const a = document.createElement('a');
        a.href = url;
        a.download = baseName(node.relPath);
        a.rel = 'noopener';
        document.body.appendChild(a);
        a.click();
        a.remove();
        toast('ok', '已交给浏览器下载，进度和速度看浏览器的下载栏');
    } catch (e) {
        toast('err', '下载失败：' + describeError(e));
    }
}

export async function copyLink(node: TreeNode): Promise<void> {
    if (!node.fileId) {
        toast('err', '没有记录，签不出链接');
        return;
    }
    try {
        const info = await client.link(node.fileId, 3600);
        // baseUrl 为空时 SDK 返回的是站内路径，这里补成浏览器能直接打开的绝对地址
        const abs = /^https?:\/\//i.test(info.url) ? info.url : location.origin + info.url;
        await navigator.clipboard.writeText(abs);
        toast('ok', '链接已复制，1 小时内有效');
    } catch (e) {
        toast('err', '生成链接失败：' + describeError(e));
    }
}
