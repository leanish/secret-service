/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * What an executor changes its state under, one thread at a time, its update listener included. It also knows who is
 * telling the lifecycle listener something, which mostly happens without the lock.
 */
final class ExecutorLock {

    private final ReentrantLock lock = new ReentrantLock();
    private final Set<Thread> reporting = ConcurrentHashMap.newKeySet();

    /**
     * Fails when this thread is already changing the executor's state or reporting what it did, so the caller is one of
     * its listeners, or a log handler told of a listener's failure. Going on, it could wait for the very call it is part of.
     */
    void refuseListeners() {
        if (lock.isHeldByCurrentThread() || reporting.contains(Thread.currentThread())) {
            throw new IllegalStateException("A listener can't use the executor that is calling it");
        }
    }

    /** Tells the lifecycle listener something, with or without the lock. */
    void reporting(Runnable report) {
        Thread thread = Thread.currentThread();
        reporting.add(thread);
        try {
            report.run();
        } finally {
            reporting.remove(thread);
        }
    }

    <V> V locked(Supplier<V> change) {
        lock.lock();
        try {
            return change.get();
        } finally {
            lock.unlock();
        }
    }

    void locked(Runnable change) {
        lock.lock();
        try {
            change.run();
        } finally {
            lock.unlock();
        }
    }
}
