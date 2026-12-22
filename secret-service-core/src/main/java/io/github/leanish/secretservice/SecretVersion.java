/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

/** One version of a secret, read and parsed for one executor. */
final class SecretVersion<T> {

    private final String name;
    private final StoredSecret stored;
    private final T value;

    SecretVersion(String name, StoredSecret stored, T value) {
        this.name = name;
        this.stored = stored;
        this.value = value;
    }

    T value() {
        return value;
    }

    String payload() {
        return stored.payload();
    }

    /** Whether both are the same version of the secret, whatever the value's own {@code equals} says. */
    boolean isSameAs(SecretVersion<T> other) {
        return stored.equals(other.stored);
    }

    SecretVersionInfo info() {
        return new SecretVersionInfo(name, stored.createdAt());
    }
}
