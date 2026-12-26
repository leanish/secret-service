/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

/**
 * Receives what every executor of a service does, without secret values, for example to count it
 * ({@link CountingLifecycleListener}). Called synchronously and possibly by several threads at once, so it should be
 * quick. An exception it throws is logged, without its message, and changes nothing else.
 *
 * <p>It must not call the executor that is reporting to it, which fails with {@link IllegalStateException}.
 */
public interface SecretLifecycleListener {

    /** The current version was read from the store. */
    default void onLatestRetrieved(String secretName) { }

    /** The previous version was read from the store. */
    default void onPreviousRetrieved(String secretName) { }

    /** An executor starts holding a version it just read. With rotation recovery, an action succeeded with it first. */
    default void onFreshlyRetrievedSuccess(SecretVersionInfo version) { }

    /** An action rejected a version that was just read. */
    default void onFreshlyRetrievedFailure(SecretVersionInfo version) { }

    /**
     * The version an executor holds was used. With rotation recovery it follows a successful action; without it, it
     * precedes the action, and a refresh that finds the same version reports it too.
     */
    default void onCachedSuccess(SecretVersionInfo version) { }

    /** An action rejected the version an executor holds. */
    default void onCachedFailure(SecretVersionInfo version) { }

    /**
     * An update listener failed.
     *
     * @param secretName the secret's name, or the property's for an inline value
     * @param failure stands in for the listener's exception, which may quote the secret
     */
    default void onUpdateListenerFailure(String secretName, RedactedException failure) { }

    /**
     * A refresh by time failed, and the executor goes on with the version it has. It is reported again for each retry that
     * fails, and also logged as a warning.
     *
     * @param failure stands in for the original exception
     */
    default void onTimedRefreshFailure(String secretName, RedactedException failure) { }

    /**
     * A refresh by time failed, and the version the executor had is too old to use, see
     * {@link SecretServiceBuilder#maxAgeIfError}. Runs fail until the store answers. It is reported once, when the version
     * is dropped, and also logged as an error.
     *
     * @param failure stands in for the original exception, which the run throws
     */
    default void onStaleVersionDropped(String secretName, RedactedException failure) { }
}
