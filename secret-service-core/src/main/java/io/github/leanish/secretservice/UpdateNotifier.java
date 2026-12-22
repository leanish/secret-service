/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import org.jspecify.annotations.Nullable;

/** Tells an executor's update listener what the executor works with. The executor makes one call at a time. */
final class UpdateNotifier<T> {

    private final String reportedName;
    private final SecretUpdateListener<? super T> listener;
    private final LifecycleEvents events;
    private @Nullable String notifiedPayload;

    /**
     * Notifies a listener.
     *
     * @param reportedName what a failure of the listener is reported under
     */
    UpdateNotifier(String reportedName, SecretUpdateListener<? super T> listener, LifecycleEvents events) {
        this.reportedName = reportedName;
        this.listener = listener;
        this.events = events;
    }

    void notifyIfNew(SecretVersion<T> version) {
        if (!version.payload().equals(notifiedPayload)) {
            notifiedPayload = version.payload();
            notifyOf(version.value());
        }
    }

    void notifyOf(T value) {
        try {
            listener.onUpdate(value);
        } catch (Exception e) {
            events.updateListenerFailure(reportedName, e);
        }
    }
}
