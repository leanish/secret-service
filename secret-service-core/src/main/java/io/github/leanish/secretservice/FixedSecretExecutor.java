/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

/** Runs actions with a value that never changes. */
final class FixedSecretExecutor<T> implements SecretExecutor<T> {

    private final T value;
    private final Consumer<T> onFirstUse;
    private final ExecutorLock lock;
    private volatile boolean used;

    FixedSecretExecutor(T value, Consumer<T> onFirstUse, ExecutorLock lock) {
        this.value = value;
        this.onFirstUse = onFirstUse;
        this.lock = lock;
    }

    @Override
    public <R extends @Nullable Object, E extends Exception> R run(SecretAction<? super T, R, E> action) throws E {
        Objects.requireNonNull(action, "action");
        use();
        return action.apply(value);
    }

    @Override
    public void updateLatest() {
        use();
    }

    private void use() {
        lock.refuseListeners();
        if (!used) {
            lock.locked(() -> {
                if (!used) {
                    onFirstUse.accept(value);
                    used = true;
                }
            });
        }
    }
}
