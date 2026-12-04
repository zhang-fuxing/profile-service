import { reactive } from 'vue';
import { client, describeError } from '@/lib/sdk';
import { toast } from '@/lib/toast';
import { joinPath } from '@/lib/format';

export type ItemStatus = 'pending' | 'uploading' | 'done' | 'error' | 'canceled';

export interface QueueItem {
    id: number;
    file: File;
    relPath: string;
    size: number;
    uploaded: number;
    speedBps: number;
    status: ItemStatus;
    error: string;
    fileId: string;
    controller: AbortController | null;
}

/**
 * 上传队列。
 *
 * <p>文件之间串行、文件内部走 SDK 的分片并发：并发几十个文件看起来热闹，
 * 实际每个都在抢带宽，速度反而更差，失败面也更大。</p>
 */
export const queue = reactive({
    items: [] as QueueItem[],
    running: false,
    open: false,
    concurrency: 4,
    /** 0 表示不限，单位字节/秒 */
    maxSpeed: 0,
    /**
     * 分片大小，默认 8MB。
     *
     * <p>服务端默认 64MB，但进度是「整片确认才算数」的：64MB 一片在 10MB/s 限速下再除以并发 4，
     * 一片要 25 秒才回来一次，进度条会长时间停在 0 B，看着像没在传。
     * 8MB 在任何档限速下都能几秒跳一次，断点续传的粒度也更细。服务端允许 1MB~256MB。</p>
     */
    chunkSize: 8 * 1024 * 1024,
    /** 重名处理，与后端 overwritePolicy 取值一致 */
    policy: 'rename' as OverwritePolicy,
});

/** 后端 overwritePolicy 的四个取值 */
export type OverwritePolicy = 'rename' | 'overwrite' | 'skip' | 'fail';

let seq = 0;

export function pendingCount(): number {
    return queue.items.filter((i) => i.status === 'pending').length;
}

export function activeCount(): number {
    return queue.items.filter((i) => i.status === 'uploading').length;
}

export function hasFinished(): boolean {
    return queue.items.some((i) => i.status === 'done' || i.status === 'error' || i.status === 'canceled');
}

/**
 * 加入队列。
 *
 * <p>选了整个文件夹时 File 上带 webkitRelativePath（如 photo/2026/a.jpg），
 * 用它保住层级；单文件则落到当前目录。</p>
 */
export function enqueue(files: File[], dir: string): void {
    let added = 0;
    for (const file of files) {
        const rel = (file as File & { webkitRelativePath?: string }).webkitRelativePath || file.name;
        const relPath = joinPath(dir, rel);
        queue.items.push({
            id: ++seq,
            file,
            relPath,
            size: file.size,
            uploaded: 0,
            speedBps: 0,
            status: 'pending',
            error: '',
            fileId: '',
            controller: null,
        });
        added += 1;
    }
    if (added) {
        queue.open = true;
        toast('info', `已加入队列：${added} 个文件`);
    }
}

export async function run(rootId: string): Promise<void> {
    if (queue.running) {
        return;
    }
    if (!rootId) {
        toast('err', '还没有选择安全目录');
        return;
    }
    const todo = queue.items.filter((i) => i.status === 'pending');
    if (!todo.length) {
        toast('info', '队列里没有待上传的文件');
        return;
    }
    queue.running = true;
    try {
        for (const item of todo) {
            // 等的时候可能被取消，跳过就行
            if (item.status !== 'pending') {
                continue;
            }
            await uploadOne(item, rootId);
        }
    } finally {
        queue.running = false;
    }
}

async function uploadOne(item: QueueItem, rootId: string): Promise<void> {
    item.status = 'uploading';
    item.error = '';
    item.uploaded = 0;
    item.speedBps = 0;
    const controller = new AbortController();
    item.controller = controller;
    const startedAt = performance.now();
    // 续传时第一个回调里的 uploaded 是历史进度，减掉它才是本次真正传的量
    let baseUploaded = -1;
    try {
        const res = await client.uploadHuge({
            rootId,
            relPath: item.relPath,
            size: item.size,
            chunkSize: queue.chunkSize,
            concurrency: queue.concurrency,
            maxSpeed: queue.maxSpeed > 0 ? queue.maxSpeed : undefined,
            overwritePolicy: queue.policy,
            readChunk: (start, length) => item.file.slice(start, start + length),
            onProgress: (p) => {
                item.uploaded = p.uploaded;
                // 用「本次平均速率」而不是瞬时值：分片是整片确认的，瞬时值会在
                // 0 和两倍限速之间来回跳，看着像限速没生效
                if (baseUploaded < 0) {
                    baseUploaded = p.uploaded;
                }
                const seconds = (performance.now() - startedAt) / 1000;
                if (seconds >= 0.5) {
                    item.speedBps = Math.round((p.uploaded - baseUploaded) / seconds);
                }
            },
            signal: controller.signal,
        });
        item.uploaded = item.size;
        item.speedBps = 0;
        item.fileId = res.fileId || '';
        item.status = res.skipped ? 'done' : 'done';
    } catch (e) {
        if (controller.signal.aborted) {
            item.status = 'canceled';
            item.error = '已取消（服务端断点保留，重新上传可续传）';
        } else {
            item.status = 'error';
            item.error = describeError(e);
        }
    } finally {
        item.controller = null;
    }
}

export function cancel(item: QueueItem): void {
    if (item.status === 'pending') {
        item.status = 'canceled';
        item.error = '未开始就取消了';
        return;
    }
    item.controller?.abort();
}

export function clearFinished(): void {
    const keep = queue.items.filter((i) => i.status === 'pending' || i.status === 'uploading');
    queue.items.splice(0, queue.items.length, ...keep);
}

export function totals(): { bytes: number; uploaded: number; done: number; failed: number } {
    let bytes = 0;
    let uploaded = 0;
    let done = 0;
    let failed = 0;
    for (const i of queue.items) {
        bytes += i.size;
        uploaded += i.uploaded;
        if (i.status === 'done') {
            done += 1;
        }
        if (i.status === 'error') {
            failed += 1;
        }
    }
    return { bytes, uploaded, done, failed };
}
