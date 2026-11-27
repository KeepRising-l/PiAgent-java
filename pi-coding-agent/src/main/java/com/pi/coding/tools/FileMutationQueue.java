package com.pi.coding.tools;

import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Per-file mutation lock queue preventing concurrent edit/write tools from
 * clobbering each other on the same canonical path (mirrors Pi's file-mutation-queue.ts).
 */
public final class FileMutationQueue {

    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private FileMutationQueue() {
    }

    @FunctionalInterface
    public interface IoSupplier<T> {
        T get() throws Exception;
    }

    public static <T> T withLock(Path filePath, IoSupplier<T> action) throws Exception {
        Path key = filePath.toAbsolutePath().normalize();
        ReentrantLock lock = LOCKS.computeIfAbsent(key, k -> new ReentrantLock());
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
