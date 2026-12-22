/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

/**
 * Installs a secret somewhere else when an executor's working value changes, for example a session's signing key.
 *
 * <p>The value is the one that works now, which after a fallback is the previous version, not the newest. The executor
 * calls it synchronously, one change at a time, on the thread that caused the change, and not again for the same content.
 * Other threads may already run actions with the value during the call. An exception it throws changes nothing: it goes to
 * {@link SecretLifecycleListener#onUpdateListenerFailure}, and the listener isn't called again for that value.
 *
 * <p>It must not call the executor that is notifying it, which fails with {@link IllegalStateException}, nor use another
 * executor whose own listener uses this one, which can deadlock.
 */
@FunctionalInterface
public interface SecretUpdateListener<T> {

    void onUpdate(T secret);
}
