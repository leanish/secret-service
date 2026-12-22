/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

/** Executors over a value known in advance, without a service, for tests and local development. */
public final class SecretExecutors {

    private SecretExecutors() { }

    public static <T> SecretExecutor<T> fixed(T value) {
        return new FixedSecretExecutor<>(
                Objects.requireNonNull(value, "value"), unchanged -> { }, new ExecutorLock());
    }

    public static SecretExecutor<SimpleSecret> fixedSimple(String value) {
        return fixed(new SimpleSecret(value));
    }
}
