/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.DoubleSupplier;

import org.jspecify.annotations.Nullable;

import io.github.leanish.secretservice.StoreFetcher.Answer;

/** Says when an executor's refresh by time is due, and until when the version it holds can be used without one. */
final class RefreshTimer {

    private static final Duration LONGEST_WAIT_AFTER_A_FAILURE = Duration.ofMinutes(1);
    private static final int RANDOM_STEPS = 1_000;

    private final RefreshPolicy policy;
    private final Clock clock;
    private final DoubleSupplier random;
    private volatile @Nullable Schedule schedule;
    /** The order of the answer that restarted this. Only used while holding this object's monitor. */
    private long lastOrder;

    /**
     * A timer that is never due when the policy has no interval.
     *
     * @param random gives numbers from 0, included, to 1, excluded
     */
    RefreshTimer(RefreshPolicy policy, Clock clock, DoubleSupplier random) {
        this.policy = policy;
        this.clock = clock;
        this.random = random;
    }

    /**
     * Starts waiting from the moment the store gave this answer, unless a newer one already restarted this. Runs that read
     * at the same time may get here in another order, after spending their time on parsing.
     */
    synchronized void restart(Answer current) {
        Duration interval = policy.interval();
        if (interval != null && current.order() > lastOrder) {
            lastOrder = current.order();
            Instant readAt = current.fetchedAt();
            schedule = new Schedule(interval, readAt, readAt, interval.minus(ahead(interval)), false);
        }
    }

    /** Waits a little before the next try, after a refresh that was due failed. */
    synchronized void postpone() {
        Schedule failed = schedule;
        Instant now = clock.instant();
        if (failed != null && isDue(failed, now)) {
            Duration tenth = failed.interval().dividedBy(10);
            Duration pause = tenth.compareTo(LONGEST_WAIT_AFTER_A_FAILURE) < 0 ? tenth : LONGEST_WAIT_AFTER_A_FAILURE;
            schedule = new Schedule(failed.interval(), failed.readAt(), now, pause, true);
        }
    }

    boolean isDue() {
        Schedule current = schedule;
        return current != null && isDue(current, clock.instant());
    }

    /** Whether the held version can be used without waiting for a refresh: it's in time, or the last refresh failed recently. */
    boolean isUsable() {
        Schedule current = schedule;
        return current == null || isUsable(current, clock.instant());
    }

    private boolean isDue(Schedule current, Instant now) {
        return Duration.between(current.waitingSince(), now).compareTo(current.pause()) >= 0 || !isUsable(current, now);
    }

    private boolean isUsable(Schedule current, Instant now) {
        Duration overdue = Duration.between(current.readAt(), now).minus(current.interval());
        return overdue.isNegative() || (current.failing() && overdue.compareTo(policy.staleIfError()) < 0);
    }

    /** Up to a tenth of the interval, so the processes that read at the same time don't all read again together. */
    private Duration ahead(Duration interval) {
        return policy.ahead()
                ? interval.dividedBy(10L * RANDOM_STEPS).multipliedBy((long) (random.getAsDouble() * RANDOM_STEPS))
                : Duration.ZERO;
    }

    /**
     * What to do about one answer of the store.
     *
     * @param readAt when the store gave it
     * @param waitingSince when it was read or, after a failure to refresh it, when that happened
     * @param pause how long after that a refresh is due
     * @param failing whether the last refresh failed
     */
    private record Schedule(Duration interval, Instant readAt, Instant waitingSince, Duration pause, boolean failing) { }
}
