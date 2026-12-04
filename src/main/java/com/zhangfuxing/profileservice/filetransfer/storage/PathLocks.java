package com.zhangfuxing.profileservice.filetransfer.storage;

import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 按目录分桶的可重入锁。
 *
 * <p>并发写同一目录时，"判断文件是否存在" 与 "创建文件" 之间存在竞态，
 * 两个请求可能同时选中 {@code a(1).txt}。这里用固定数量的锁按目录哈希分桶，
 * 既避免锁对象无限增长，也保证同一目录的冲突检测与移动是串行的。</p>
 */
@Component
public class PathLocks {

    private static final int BUCKETS = 128;

    private final ReentrantLock[] locks = new ReentrantLock[BUCKETS];

    public PathLocks() {
        for (int i = 0; i < BUCKETS; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    public <T> T withLock(Path key, Supplier<T> action) {
        ReentrantLock lock = locks[Math.floorMod(String.valueOf(key).hashCode(), BUCKETS)];
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
