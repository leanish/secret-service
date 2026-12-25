/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

/** Runs actions once with the version its cache holds, which only a refresh changes. */
final class PlainSecretExecutor<T> implements SecretExecutor<T> {

    private final SecretCache<T> cache;
    private final ExecutorLock lock;

    PlainSecretExecutor(SecretCache<T> cache, ExecutorLock lock) {
        this.cache = cache;
        this.lock = lock;
    }

    @Override
    public <R extends @Nullable Object, E extends Exception> R run(SecretAction<? super T, R, E> action) throws E {
        Objects.requireNonNull(action, "action");
        lock.refuseListeners();
        return action.apply(cache.get().value());
    }

    @Override
    public void updateLatest() {
        lock.refuseListeners();
        cache.refresh();
    }
}
