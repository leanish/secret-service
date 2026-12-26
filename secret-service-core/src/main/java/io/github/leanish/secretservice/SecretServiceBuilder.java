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
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

/** Configures a {@link SecretService}. Not safe for concurrent use. */
public final class SecretServiceBuilder {

    private @Nullable Function<String, @Nullable String> propertySource;
    private @Nullable SecretStore store;
    private @Nullable String externalReferencePrefix;
    private SecretLifecycleListener lifecycleListener = new SecretLifecycleListener() { };
    private @Nullable Duration refreshInterval;
    private boolean refreshAhead = true;
    private Duration staleIfError = Duration.ofHours(1);
    private Duration minRefetchInterval = Duration.ZERO;
    private Clock clock = Clock.systemUTC();
    private DoubleSupplier random = () -> ThreadLocalRandom.current().nextDouble();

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
     * How long an executor uses a stored secret after reading its current version, before a run reads it again. Off by
     * default. {@link #refreshAhead} and {@link #staleIfError} say how strict it is. See
     * {@link SecretExecutorBuilder#withRefreshInterval}.
     */
    public SecretServiceBuilder refreshInterval(Duration interval) {
        this.refreshInterval = Objects.requireNonNull(interval, "interval");
        return this;
    }

    /**
     * Whether to refresh a little before the interval passes, at a random moment that is much more likely the closer it is to the
     * end: 2 % of the interval before it on average, and never more than 10 %. The run that refreshes waits for the store
     * and the others go on with the version they have, and processes that started together don't all ask the store at once.
     * On by default. When off, the refresh is due exactly when the interval passes. It has no effect
     * without a refresh interval.
     */
    public SecretServiceBuilder refreshAhead(boolean enabled) {
        this.refreshAhead = enabled;
        return this;
    }

    /**
     * How long after the refresh interval a version can still be used while refreshing it fails, whatever the failure. One
     * hour by default. After that, runs fail until the store answers. Zero turns it off: no version is used after its
     * interval. It has no effect without a refresh interval.
     *
     * <p>Each failed refresh is logged and reported, see {@link SecretLifecycleListener#onTimedRefreshFailure}, and so is
     * the moment the version gets too old, see {@link SecretLifecycleListener#onStaleVersionDropped}.
     */
    public SecretServiceBuilder staleIfError(Duration limit) {
        this.staleIfError = Objects.requireNonNull(limit, "limit");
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

    /** Chooses the moments of {@link #refreshAhead}, with numbers from 0, included, to 1, excluded. For tests. */
    SecretServiceBuilder random(DoubleSupplier random) {
        this.random = random;
        return this;
    }

    /**
     * Builds the service, without calling the store.
     *
     * @throws IllegalStateException when the property source is missing, only one of store and prefix is set, or the
     *         prefix isn't valid
     * @throws IllegalArgumentException when the refresh interval isn't positive, or the minimum refetch interval or the
     *         stale-if-error limit is negative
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
        if (staleIfError.isNegative()) {
            throw new IllegalArgumentException("The stale-if-error limit is negative: " + staleIfError);
        }
        return new DefaultSecretService(propertySource, externalSecrets(), lifecycleListener,
                new RefreshPolicy(refreshInterval, refreshAhead, staleIfError), clock, random);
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
