/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import org.jspecify.annotations.Nullable;

/**
 * Runs code with one secret, holding its working version in memory. Safe for concurrent use; actions may run at the same
 * time.
 */
public interface SecretExecutor<T> {

    /**
     * Runs the action on the calling thread with the secret's working version, reading it from the store first when the
     * executor holds none. Don't let the secret escape the action: a copy kept elsewhere isn't refreshed.
     *
     * @return the action's result
     * @throws E when the action fails; after a failed second attempt, with the first failure as suppressed
     * @throws SecretStoreException when the store failed and this run was waiting for another's read, or came within the
     *     service's minimum refetch interval after it; the run that calls the store gets the store's own exception
     * @throws UnknownSecretException when the store has no such secret
     * @throws InvalidSecretFormatException when the stored secret can't be read as the secret's type
     */
    <R extends @Nullable Object, E extends Exception> R run(SecretAction<? super T, R, E> action) throws E;

    /**
     * Picks up the store's current version. An executor built with {@link SecretExecutorBuilder#withAutoUpdateOn} only
     * drops the version it holds, so its next run reads the current one; any other reads it now, and this call fails if
     * that does. On an inline value it does nothing but the first notification of the update listener.
     */
    void updateLatest();
}
