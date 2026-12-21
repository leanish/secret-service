/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

/** Reports to the service's lifecycle listener, whose exceptions are logged and go no further. */
final class LifecycleEvents {

    private static final Logger LOGGER = System.getLogger(SecretLifecycleListener.class.getName());

    private final SecretLifecycleListener listener;

    LifecycleEvents(SecretLifecycleListener listener) {
        this.listener = listener;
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

    private static void report(Runnable event) {
        try {
            event.run();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "The secret lifecycle listener failed", e);
        }
    }
}
