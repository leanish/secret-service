/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import org.jspecify.annotations.Nullable;

/** Code that uses a secret. */
@FunctionalInterface
public interface SecretAction<T, R extends @Nullable Object, E extends Exception> {

    R apply(T secret) throws E;
}
