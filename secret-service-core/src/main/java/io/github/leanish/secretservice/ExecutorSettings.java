/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Duration;

import org.jspecify.annotations.Nullable;

import lombok.With;

/** What an executor is built from. */
@With
record ExecutorSettings<T>(
        String propertyName,
        SecretParser<T> parser,
        @Nullable Class<? extends Exception> trigger,
        SecretUpdateListener<? super T> updateListener,
        @Nullable Duration refreshInterval) { }
