package com.zhangfuxing.profileservice.filetransfer.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 进行中的传输登记表，供管理端看「谁在传、传什么、跑多快」。
 *
 * <p>三个容易踩的点，这里都处理了：</p>
 * <ol>
 *   <li><b>按任务登记而不是按请求</b>：分片上传一个 500GB 文件会拆成几千个 HTTP 请求，
 *       每片都新建一条的话，列表里编号一直变、「已传」一直从 0 开始。所以同一个 uploadId
 *       复用同一个条目，在途请求数用引用计数记。</li>
 *   <li><b>关掉请求不等于传输结束</b>：片与片之间客户端要算哈希、等响应，有几百毫秒到几秒的空档。
 *       一 close 就摘掉会让面板一会有、一会没有。现在改成标记空闲、延迟摘除。</li>
 *   <li><b>速率用滑动窗口</b>：前后两次采样做差，单片抖动就能让数值从 30MB/s 掉到 0。
 *       改成最近几次采样一起平均，既跟得上又不跳。</li>
 * </ol>
 *
 * <p>纯内存结构，进程重启即清空：它描述的是「此刻正在发生什么」，不是账本。</p>
 */
@Slf4j
@Component
public class TransferTracker {

    /** 速率窗口保留的采样点数：1 秒一个，6 个约 5~6 秒 */
    private static final int SPEED_WINDOW = 6;
    /** 最后一次读到字节之后还留这么久，覆盖分片间隙，避免列表闪烁 */
    private static final long IDLE_EVICT_MILLIS = 10_000L;
    /** 算并发任务数时，空闲多久之内仍当作「还在传」 */
    private static final long CONCURRENCY_WINDOW_MILLIS = 3_000L;
    /** 窗口跨度小于这个值就先不算速率，避免刚登记就除出个离谱数字 */
    private static final long MIN_SPEED_SPAN_NANOS = 500_000_000L;
    /**
     * 空闲超过这么久就把速率清零。
     *
     * <p>滑动窗口会保留最近几秒的增量，传完之后窗口里还躺着旧数据，
     * 于是列表里会出现「状态空闲、速率 25MB/s」，总速率也跟着虚高，
     * 看上去像「任务已经结束但还在跑」。这个窗口比分片间隙长，正常传输不会误清。</p>
     */
    private static final long SPEED_IDLE_ZERO_MILLIS = 2_000L;

    private final Map<String, Entry> active = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    /**
     * 一次传输的对外快照。
     *
     * @param id         进程内唯一编号（同一任务从头到尾不变）
     * @param kind       UPLOAD / DOWNLOAD
     * @param uploadId   分片会话 id，普通上传为空
     * @param relPath    目标路径（下载时为文件名）
     * @param ip         客户端地址
     * @param principal  调用方名称
     * @param bytes      本次任务已传输的总字节（跨分片累加）
     * @param speedBps   滑动窗口算出的速率（字节/秒）
     * @param startedAt  任务开始时间（epoch 毫秒）
     * @param running    此刻是否有请求在途；false 表示处在分片间隙、正在等下一片
     * @param idleMillis 距最后一次读到字节过去了多久
     */
    public record Snapshot(String id, String kind, String uploadId, String relPath, String ip,
                           String principal, long bytes, long speedBps, long startedAt,
                           boolean running, long idleMillis) {
    }

    /**
     * 登记一次传输。同一个 uploadId 复用已有条目，不新建。
     *
     * @param kind      UPLOAD 或 DOWNLOAD
     * @param uploadId  分片会话 id，可为空
     * @param relPath   目标路径
     * @param ip        客户端地址
     * @param principal 调用方名称
     */
    public Handle begin(String kind, String uploadId, String relPath, String ip, String principal) {
        Entry entry;
        if (uploadId != null && !uploadId.isEmpty()) {
            String key = kind + ":upload:" + uploadId;
            entry = active.get(key);
            if (entry == null) {
                Entry created = new Entry(kind + "-" + sequence.incrementAndGet(), kind, uploadId,
                        relPath, ip, principal);
                entry = active.computeIfAbsent(key, ignored -> created);
            }
        } else {
            // 单次请求型传输（普通上传、下载）：一次请求一条，用完自然回收
            entry = new Entry(kind + "-" + sequence.incrementAndGet(), kind, null,
                    relPath, ip, principal);
            active.put(kind + ":req:" + entry.id, entry);
        }
        entry.open.incrementAndGet();
        entry.lastActiveMillis = System.currentTimeMillis();
        return new Handle(entry);
    }

    /**
     * 某地址当前正在进行的「任务」数。
     *
     * <p>并发上限卡的是任务不是请求：一个 500GB 文件会拆成几千个分片请求，
     * 按请求数算的话并发上限永远爆表。所以同一 uploadId 只算一个任务；
     * 分片间隙里的任务靠 {@link #CONCURRENCY_WINDOW_MILLIS} 兜住，不会因为刚好没请求就被漏算。</p>
     */
    public long activeTasksOf(String ip) {
        long now = System.currentTimeMillis();
        Set<String> tasks = new HashSet<>();
        for (Entry e : active.values()) {
            if (ip == null || !ip.equals(e.ip)) {
                continue;
            }
            boolean live = e.open.get() > 0 || now - e.lastActiveMillis <= CONCURRENCY_WINDOW_MILLIS;
            if (live) {
                tasks.add(e.uploadId != null ? "upload:" + e.uploadId : e.id);
            }
        }
        return tasks.size();
    }

    /**
     * 主动摘掉一个上传会话的条目。
     *
     * <p>complete / cancel 成功后调用，让控制台立刻干净；靠 10 秒空闲兜底的话，
     * 用户会看到「本地已完成、服务端还在跑」这种自相矛盾的画面。</p>
     *
     * <p>只摘没有在途请求的条目：万一还有并发的分片请求在写，就交给
     * {@link #sample()} 的兜底逻辑处理，不硬删。</p>
     *
     * @param uploadId 分片会话 id，为空时什么都不做
     */
    public void finish(String uploadId) {
        if (uploadId == null || uploadId.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Entry> item : active.entrySet()) {
            Entry e = item.getValue();
            if (uploadId.equals(e.uploadId) && e.open.get() <= 0) {
                active.remove(item.getKey(), e);
            }
        }
    }

    /** 当前所有传输：在传的在前，其次按速率倒序 */
    public List<Snapshot> snapshot() {
        long now = System.currentTimeMillis();
        List<Snapshot> list = new ArrayList<>(active.size());
        for (Entry e : active.values()) {
            list.add(new Snapshot(e.id, e.kind, e.uploadId, e.relPath, e.ip, e.principal,
                    e.bytes.get(), e.speedBps, e.startedAt,
                    e.open.get() > 0, Math.max(0, now - e.lastActiveMillis)));
        }
        list.sort(Comparator.comparing(Snapshot::running).reversed()
                .thenComparing(Comparator.comparingLong(Snapshot::speedBps).reversed()));
        return list;
    }

    /** 每秒采一次：算滑动窗口速率，顺手把真正结束的条目摘掉 */
    @Scheduled(fixedDelay = 1000L, initialDelay = 1000L)
    public void sample() {
        long nowNanos = System.nanoTime();
        long nowMillis = System.currentTimeMillis();
        for (Entry e : active.values()) {
            synchronized (e) {
                long bytes = e.bytes.get();
                e.points.addLast(new Point(nowNanos, bytes));
                while (e.points.size() > SPEED_WINDOW) {
                    e.points.removeFirst();
                }
                Point oldest = e.points.peekFirst();
                long span = oldest == null ? 0 : nowNanos - oldest.nanos();
                if (span >= MIN_SPEED_SPAN_NANOS) {
                    long delta = bytes - oldest.bytes();
                    e.speedBps = Math.max(0,
                            Math.round(delta / (span / 1_000_000_000.0)));
                }
                // 已经没在读字节：速率为 0，别让窗口里的历史增量一直挂着
                if (e.open.get() <= 0 && nowMillis - e.lastActiveMillis > SPEED_IDLE_ZERO_MILLIS) {
                    e.speedBps = 0;
                }
                // 没有在途请求、且这么久没读到新字节，才认定这次传输真的结束了
                if (e.open.get() <= 0 && nowMillis - e.lastActiveMillis > IDLE_EVICT_MILLIS) {
                    active.values().remove(e);
                }
            }
        }
    }

    /** 计数输入流：读到多少就记多少 */
    public InputStream counting(InputStream in, Handle handle) {
        return new FilterInputStream(in) {
            @Override
            public int read() throws IOException {
                int b = super.read();
                if (b >= 0) {
                    handle.add(1);
                }
                return b;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = super.read(buffer, offset, length);
                if (read > 0) {
                    handle.add(read);
                }
                return read;
            }
        };
    }

    /** 计数输出流 */
    public OutputStream counting(OutputStream out, Handle handle) {
        return new FilterOutputStream(out) {
            @Override
            public void write(int b) throws IOException {
                out.write(b);
                handle.add(1);
            }

            @Override
            public void write(byte[] buffer, int offset, int length) throws IOException {
                out.write(buffer, offset, length);
                handle.add(length);
            }
        };
    }

    /** 一次采样的计数点：纳秒时刻 + 当时累计字节 */
    private record Point(long nanos, long bytes) {
    }

    private static final class Entry {
        private final String id;
        private final String kind;
        private final String uploadId;
        private final String relPath;
        private final String ip;
        private final String principal;
        private final long startedAt = System.currentTimeMillis();
        private final AtomicLong bytes = new AtomicLong();
        /** 在途请求数：同一任务多片并发时大于 1 */
        private final AtomicInteger open = new AtomicInteger();
        /** 速率窗口，只在 sample() 里读写，用 Entry 自己当锁 */
        private final ArrayDeque<Point> points = new ArrayDeque<>(SPEED_WINDOW + 1);
        private volatile long lastActiveMillis = System.currentTimeMillis();
        private volatile long speedBps;

        private Entry(String id, String kind, String uploadId, String relPath, String ip, String principal) {
            this.id = id;
            this.kind = kind;
            this.uploadId = uploadId;
            this.relPath = relPath;
            this.ip = ip;
            this.principal = principal;
        }
    }

    /**
     * 一次传输的句柄，关闭表示这一片/这次请求结束。
     *
     * <p>注意：关闭不再立刻从登记表摘除。分片上传的请求之间有空档，
     * 立刻摘掉会让管理端列表一闪一闪；真正的摘除交给 {@link #sample()} 按空闲时间判断。</p>
     */
    public final class Handle implements AutoCloseable {

        private final Entry entry;

        private Handle(Entry entry) {
            this.entry = entry;
        }

        public void add(long bytes) {
            entry.bytes.addAndGet(bytes);
            entry.lastActiveMillis = System.currentTimeMillis();
        }

        public String id() {
            return entry.id;
        }

        @Override
        public void close() {
            entry.open.decrementAndGet();
            entry.lastActiveMillis = System.currentTimeMillis();
        }
    }
}
