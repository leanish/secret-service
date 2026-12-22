/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

/** Reports what one executor does to the service's lifecycle listener, whose exceptions are logged and go no further. */
final class LifecycleEvents {

    private static final Logger LOGGER = System.getLogger(SecretLifecycleListener.class.getName());

    private final SecretLifecycleListener listener;
    private final ExecutorLock lock;

    LifecycleEvents(SecretLifecycleListener listener, ExecutorLock lock) {
        this.listener = listener;
        this.lock = lock;
    }

    void latestRetrieved(String secretName) {
        report(() -> listener.onLatestRetrieved(secretName));
    }

    void previousRetrieved(String secretName) {
        report(() -> listener.onPreviousRetrieved(secretName));
    }

    void freshSuccess(SecretVersion<?> version) {
        report(() -> listener.onFreshlyRetrievedSuccess(version.info()));
    }

    void freshFailure(SecretVersion<?> version) {
        report(() -> listener.onFreshlyRetrievedFailure(version.info()));
    }

    void cachedSuccess(SecretVersion<?> version) {
        report(() -> listener.onCachedSuccess(version.info()));
    }

    void cachedFailure(SecretVersion<?> version) {
        report(() -> listener.onCachedFailure(version.info()));
    }

    void updateListenerFailure(String name, Exception failure) {
        report(() -> listener.onUpdateListenerFailure(name, RedactedException.of(failure)));
    }

    void timedRefreshFailure(String secretName, Exception failure) {
        report(() -> listener.onTimedRefreshFailure(secretName, RedactedException.of(failure)));
    }

    /** Logging a failure is part of the report: a log handler that used the executor could wait for itself as well. */
    private void report(Runnable event) {
        lock.reporting(() -> {
            try {
                event.run();
            } catch (Exception e) {
                warn(RedactedException.of(e));
            }
        });
    }

    /** The listener got no secret, but its exception may come from code that has one. */
    private static void warn(RedactedException failure) {
        try {
            LOGGER.log(Level.WARNING, "The secret lifecycle listener failed", failure);
        } catch (Exception e) {
            // A logging backend that fails must not affect the executor either, and there is nobody left to tell.
        }
    }
}
