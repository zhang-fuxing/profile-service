/** 1024 进制的人类可读体积，保留一位小数；0 也显示 0 B 而不是空 */
export function bytes(n: number | null | undefined): string {
    const v = Number(n || 0);
    if (v <= 0) {
        return '0 B';
    }
    const units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB'];
    let i = 0;
    let x = v;
    while (x >= 1024 && i < units.length - 1) {
        x /= 1024;
        i += 1;
    }
    return `${x >= 100 ? x.toFixed(0) : x.toFixed(1)} ${units[i]}`;
}

/** 速度：0 或未知显示「—」，免得让人以为卡住了 */
export function speed(bps: number | null | undefined): string {
    const v = Number(bps || 0);
    return v > 0 ? `${bytes(v)}/s` : '—';
}

/** 百分比，0~100，保留整数 */
export function percent(done: number, total: number): number {
    if (!total) {
        return 0;
    }
    return Math.min(100, Math.round((done / total) * 100));
}

const ICONS: Array<[string[], string]> = [
    [['png', 'jpg', 'jpeg', 'gif', 'bmp', 'webp', 'svg', 'heic'], '🖼'],
    [['zip', 'rar', '7z', 'tar', 'gz', 'tgz', 'xz'], '📦'],
    [['mp4', 'mkv', 'avi', 'mov', 'wmv', 'flv'], '🎬'],
    [['mp3', 'wav', 'flac', 'aac', 'm4a'], '🎵'],
    [['pdf'], '📕'],
    [['doc', 'docx'], '📘'],
    [['xls', 'xlsx', 'csv'], '📗'],
    [['ppt', 'pptx'], '📙'],
    [['txt', 'md', 'log', 'json', 'yml', 'yaml', 'xml'], '📄'],
];

/** 按扩展名给个图标；目录固定用文件夹 */
export function iconOf(name: string, isDir: boolean): string {
    if (isDir) {
        return '📁';
    }
    const dot = name.lastIndexOf('.');
    const ext = dot >= 0 ? name.slice(dot + 1).toLowerCase() : '';
    for (const [exts, ico] of ICONS) {
        if (exts.includes(ext)) {
            return ico;
        }
    }
    return '📄';
}

/** 拼相对路径：两侧斜杠都规整掉，空段直接跳过 */
export function joinPath(...parts: string[]): string {
    return parts
        .map((p) => String(p || '').replace(/^\/+|\/+$/g, ''))
        .filter(Boolean)
        .join('/');
}

/** 父目录：'' 表示根，所以根下的 demo 返回 '' */
export function parentOf(path: string): string {
    const cut = path.lastIndexOf('/');
    return cut < 0 ? '' : path.slice(0, cut);
}

/** 路径最后一段 */
export function baseName(path: string): string {
    const cut = path.lastIndexOf('/');
    return cut < 0 ? path : path.slice(cut + 1);
}

/** 状态码 → 人话（上传队列用） */
export function statusText(status: string): string {
    const map: Record<string, string> = {
        pending: '排队中',
        uploading: '上传中',
        done: '已完成',
        error: '失败',
        canceled: '已取消',
        skipped: '秒传命中',
    };
    return map[status] || status;
}
