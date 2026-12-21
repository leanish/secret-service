/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/** What an executor changes its state under, one thread at a time, its update listener included. */
final class ExecutorLock {

    private final ReentrantLock lock = new ReentrantLock();

    /** Fails when this thread is already changing the executor's state, so the caller is one of its listeners. */
    void refuseListeners() {
        if (lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("A listener can't use the executor that is calling it");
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
