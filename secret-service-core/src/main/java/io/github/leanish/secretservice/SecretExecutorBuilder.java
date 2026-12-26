/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Duration;

/**
 * Configures a {@link SecretExecutor} for one property. Immutable: each {@code with...} call returns a new builder, and
 * one builder may build several independent executors.
 */
public interface SecretExecutorBuilder<T> {

    /**
     * Makes the executor recover from a rotation. When the action fails with an instance of this class, meaning "this
     * version of the secret was rejected", it runs once more with another version: the store's current one or, when that
     * is the one that failed, the previous one. The action must therefore be safe to run twice.
     *
     * <p>{@link IllegalSecretException} is there for actions that have no better exception to throw. Has no effect on an
     * inline value, which has no other version.
     */
    SecretExecutorBuilder<T> withAutoUpdateOn(Class<? extends Exception> trigger);

    /** Tells this listener the value the executor works with, first and then whenever it changes. */
    SecretExecutorBuilder<T> withUpdateListener(SecretUpdateListener<? super T> listener);

    /**
     * How long the executor uses a version after reading the current one from the store. Then a run reads it again; no
     * thread runs in the background. Overrides the service's interval, which is 5 minutes by default.
     *
     * <p>That read happens {@linkplain SecretServiceBuilder#refreshAhead a little earlier} by default. If it fails, the
     * executor reports {@link SecretLifecycleListener#onTimedRefreshFailure}, tries again after a tenth of the interval, a
     * minute at most, and meanwhile keeps its version for as long as {@link SecretServiceBuilder#maxAgeIfError} allows.
     * After that it reports {@link SecretLifecycleListener#onStaleVersionDropped}, and its runs fail until the store answers.
     *
     * @throws IllegalArgumentException when the interval isn't positive
     */
    SecretExecutorBuilder<T> withRefreshInterval(Duration interval);

    /**
     * Reads the property and builds the executor. It never calls the store: a stored secret that is missing or malformed
     * shows on the first run or, without {@link #withAutoUpdateOn}, on {@link SecretExecutor#updateLatest()}.
     *
     * @throws IllegalStateException when the property has no value
     * @throws IllegalArgumentException when the property holds the reference prefix without a name
     * @throws InvalidSecretFormatException when an inline value can't be read as the secret's type
     */
    SecretExecutor<T> build();
}
