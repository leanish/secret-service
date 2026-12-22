/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

/** Configures a {@link SecretService}. Not safe for concurrent use. */
public final class SecretServiceBuilder {

    private @Nullable Function<String, @Nullable String> propertySource;
    private @Nullable SecretStore store;
    private @Nullable String externalReferencePrefix;
    private SecretLifecycleListener lifecycleListener = new SecretLifecycleListener() { };
    private @Nullable Duration refreshInterval;
    private Duration minRefetchInterval = Duration.ZERO;
    private Clock clock = Clock.systemUTC();

    SecretServiceBuilder() { }

    /** Required: looks up a property, returning null when it has no value. */
    public SecretServiceBuilder propertySource(Function<String, @Nullable String> propertySource) {
        this.propertySource = Objects.requireNonNull(propertySource, "propertySource");
        return this;
    }

    /**
     * Where external references are read from. Goes together with {@link #externalReferencePrefix}. The service never
     * closes it.
     */
    public SecretServiceBuilder store(SecretStore store) {
        this.store = Objects.requireNonNull(store, "store");
        return this;
    }

    /**
     * What an external reference starts with, before the secret's name. It can't be empty nor start with whitespace or
     * <code>{</code>, so an inline JSON value is never sent to the store as a name.
     */
    public SecretServiceBuilder externalReferencePrefix(String prefix) {
        this.externalReferencePrefix = Objects.requireNonNull(prefix, "prefix");
        return this;
    }

    /** Receives fetch and use events of every executor. By default nothing does. */
    public SecretServiceBuilder lifecycleListener(SecretLifecycleListener listener) {
        this.lifecycleListener = Objects.requireNonNull(listener, "listener");
        return this;
    }

    /**
     * Refreshes each executor of a stored secret on its next run once this long has passed since it last read the
     * current version. Off by default. See {@link SecretExecutorBuilder#withRefreshInterval}.
     */
    public SecretServiceBuilder refreshInterval(Duration interval) {
        this.refreshInterval = Objects.requireNonNull(interval, "interval");
        return this;
    }

    /**
     * How long the store's last answer for a secret, also a failure or an absence, is reused instead of calling the
     * store again. Zero by default: only fetches that happen at the same time share an answer.
     *
     * <p>With an interval, the last answer of each secret stays in memory until the secret is read again, even if that is
     * much later. Give it less than the refresh interval: a refresh that gets the same answer again is due again at once.
     */
    public SecretServiceBuilder minRefetchInterval(Duration interval) {
        this.minRefetchInterval = Objects.requireNonNull(interval, "interval");
        return this;
    }

    /** Times {@link #refreshInterval} and {@link #minRefetchInterval}. The system's UTC clock by default. */
    public SecretServiceBuilder clock(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        return this;
    }

    /**
     * Builds the service, without calling the store.
     *
     * @throws IllegalStateException when the property source is missing, only one of store and prefix is set, or the
     *         prefix isn't valid
     * @throws IllegalArgumentException when the refresh interval isn't positive or the minimum refetch interval is
     *         negative
     */
    public SecretService build() {
        if (propertySource == null) {
            throw new IllegalStateException("A property source is required");
        }
        if ((store == null) != (externalReferencePrefix == null)) {
            throw new IllegalStateException("A store and an external reference prefix are needed together");
        }
        if (externalReferencePrefix != null) {
            requireValidPrefix(externalReferencePrefix);
        }
        if (refreshInterval != null) {
            requirePositive(refreshInterval);
        }
        if (minRefetchInterval.isNegative()) {
            throw new IllegalArgumentException("The minimum refetch interval is negative: " + minRefetchInterval);
        }
        return new DefaultSecretService(propertySource, externalSecrets(), lifecycleListener, refreshInterval, clock);
    }

    private Optional<ExternalSecrets> externalSecrets() {
        return store == null || externalReferencePrefix == null
                ? Optional.empty()
                : Optional.of(new ExternalSecrets(
                        externalReferencePrefix, new StoreFetcher(store, minRefetchInterval, clock)));
    }

    static void requirePositive(Duration refreshInterval) {
        if (!refreshInterval.isPositive()) {
            throw new IllegalArgumentException("The refresh interval isn't positive: " + refreshInterval);
        }
    }

    private static void requireValidPrefix(String prefix) {
        if (prefix.isEmpty() || prefix.startsWith("{") || Character.isWhitespace(prefix.codePointAt(0))) {
            throw new IllegalStateException(
                    "The external reference prefix is empty or starts with whitespace or '{'");
        }
    }
}
