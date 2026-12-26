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
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

/** Configures a {@link SecretService}. Not safe for concurrent use. */
public final class SecretServiceBuilder {

    private @Nullable Function<String, @Nullable String> propertySource;
    private @Nullable SecretStore store;
    private @Nullable String externalReferencePrefix;
    private SecretLifecycleListener lifecycleListener = new SecretLifecycleListener() { };
    private @Nullable Duration refreshInterval = Duration.ofMinutes(5);
    private boolean refreshAhead = true;
    private Duration maxAgeIfError = Duration.ofHours(1);
    private Clock clock = Clock.systemUTC();
    private LongSupplier nanoTime = System::nanoTime;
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
     * How long an executor uses a stored secret after reading its current version, before a run reads it again. 5 minutes by
     * default. {@link #refreshAhead} and {@link #maxAgeIfError} say how strict it is. See
     * {@link SecretExecutorBuilder#withRefreshInterval}, and {@link #withoutRefreshInterval} to turn it off.
     */
    public SecretServiceBuilder refreshInterval(Duration interval) {
        this.refreshInterval = Objects.requireNonNull(interval, "interval");
        return this;
    }

    /**
     * Turns the refresh by time off, except for executors that set their own interval. A version is then used until an action
     * rejects it or it is refreshed by hand, and nothing tells that the store is down meanwhile.
     */
    public SecretServiceBuilder withoutRefreshInterval() {
        this.refreshInterval = null;
        return this;
    }

    /**
     * Whether to refresh a little before the interval passes, from a random moment on that is much more likely the closer it is
     * to the end: about 2 % of the interval before it on average, and never more than 10 %. The run that refreshes waits for
     * the store and the others go on with the version they have, and processes that started together don't all ask the store
     * at once. On by default. When off, the refresh is due exactly when the interval passes. It has no effect without a
     * refresh interval.
     */
    public SecretServiceBuilder refreshAhead(boolean enabled) {
        this.refreshAhead = enabled;
        return this;
    }

    /**
     * How long a version can be used after it was last read while refreshing it fails, whatever the failure. One hour by
     * default. After that, runs fail until the store answers. It only extends the refresh interval: when it isn't longer than
     * that, and so with zero, no version is used after its interval. It has no effect without a refresh interval.
     *
     * <p>Each failed refresh is logged and reported, see {@link SecretLifecycleListener#onTimedRefreshFailure}, and so is
     * the moment the version gets too old, see {@link SecretLifecycleListener#onStaleVersionDropped}.
     */
    public SecretServiceBuilder maxAgeIfError(Duration maxAge) {
        this.maxAgeIfError = Objects.requireNonNull(maxAge, "maxAge");
        return this;
    }

    /**
     * Says the date when timing {@link #refreshInterval} and {@link #maxAgeIfError}. The system's UTC clock by default.
     * {@link System#nanoTime()} times them too, and the longer time counts, so stopping this clock doesn't stop them.
     */
    public SecretServiceBuilder clock(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        return this;
    }

    /** Replaces {@link System#nanoTime()}. For tests. */
    SecretServiceBuilder nanoTime(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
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
     * @throws IllegalArgumentException when the refresh interval isn't positive or the maximum age is negative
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
        if (maxAgeIfError.isNegative()) {
            throw new IllegalArgumentException("The maximum age if a refresh fails is negative: " + maxAgeIfError);
        }
        Supplier<Moment> now = now(clock, nanoTime);
        return new DefaultSecretService(propertySource, externalSecrets(now), lifecycleListener,
                new RefreshPolicy(refreshInterval, refreshAhead, maxAgeIfError), now, random);
    }

    /** Takes its sources as arguments, so that changing the builder later doesn't change a service it built. */
    private static Supplier<Moment> now(Clock clock, LongSupplier nanoTime) {
        return () -> new Moment(clock.instant(), nanoTime.getAsLong());
    }

    private Optional<ExternalSecrets> externalSecrets(Supplier<Moment> now) {
        return store == null || externalReferencePrefix == null
                ? Optional.empty()
                : Optional.of(new ExternalSecrets(externalReferencePrefix, new StoreFetcher(store, now)));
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
