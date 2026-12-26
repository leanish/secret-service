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

/** Says when a version that was read should be read again, and until when it can be used without that. */
final class RefreshTimer {

    private static final Duration LONGEST_WAIT_BEFORE_A_RETRY = Duration.ofMinutes(1);
    private static final double AVERAGE_SHARE_AHEAD = 0.02;
    private static final double LONGEST_SHARE_AHEAD = 0.1;
    private static final int PARTS = 1_000_000;

    private final RefreshPolicy policy;
    private final Clock clock;
    private final DoubleSupplier random;

    /**
     * A timer whose schedules are never due when the policy has no interval.
     *
     * @param random gives numbers from 0, included, to 1, excluded
     */
    RefreshTimer(RefreshPolicy policy, Clock clock, DoubleSupplier random) {
        this.policy = policy;
        this.clock = clock;
        this.random = random;
    }

    /** What to do about a version the store gave at this moment. */
    Schedule startingAt(Instant readAt) {
        Duration interval = policy.interval();
        return new Schedule(readAt, readAt, interval == null ? Duration.ZERO : interval.minus(ahead(interval)), false);
    }

    /**
     * The same version, to be read again a little later. If the clock went back to before it was read, its age counts from
     * now, so that it can't be used for as long as the clock went back.
     *
     * @param failing whether it is because the store failed, which allows using it past the interval
     */
    Schedule retryingLater(Schedule current, boolean failing) {
        Duration interval = policy.interval();
        if (interval == null) {
            return current;
        }
        Duration tenth = interval.dividedBy(10);
        Duration pause = tenth.compareTo(LONGEST_WAIT_BEFORE_A_RETRY) < 0 ? tenth : LONGEST_WAIT_BEFORE_A_RETRY;
        Instant now = clock.instant();
        Instant readAt = now.isBefore(current.readAt()) ? now : current.readAt();
        return new Schedule(readAt, now, pause, failing);
    }

    /** Whether to read the version again. When the clock goes back it's due at once: catching up could take hours. */
    boolean isDue(Schedule schedule) {
        if (policy.interval() == null) {
            return false;
        }
        Instant now = clock.instant();
        return now.isBefore(schedule.waitingSince())
                || hasPassed(schedule.waitingSince(), schedule.pause(), now)
                || !isUsable(schedule, now);
    }

    /** Whether the version can be used without waiting for a refresh: it's in time, or the last refresh failed recently. */
    boolean isUsable(Schedule schedule) {
        return isUsable(schedule, clock.instant());
    }

    private boolean isUsable(Schedule schedule, Instant now) {
        Duration interval = policy.interval();
        return interval == null
                || !hasPassed(schedule.readAt(), interval, now)
                || (schedule.failing() && !hasPassed(schedule.readAt(), policy.maxAgeIfError(), now));
    }

    private static boolean hasPassed(Instant since, Duration time, Instant now) {
        return Duration.between(since, now).compareTo(time) >= 0;
    }

    /**
     * How long before the interval passes to refresh, so the processes that read at the same time don't all read again
     * together. It follows an exponential distribution, as in XFetch (probabilistic early expiration): the closer to the
     * end, the more likely. Unlike there, it is drawn once for each answer and not in each run, so it doesn't depend on how
     * many runs there are.
     */
    private Duration ahead(Duration interval) {
        if (!policy.ahead()) {
            return Duration.ZERO;
        }
        double share = Math.min(LONGEST_SHARE_AHEAD, -Math.log(1 - random.getAsDouble()) * AVERAGE_SHARE_AHEAD);
        // Dividing first keeps the longest intervals from overflowing.
        return interval.dividedBy(PARTS).multipliedBy((long) (share * PARTS));
    }

    /**
     * When to read one version again.
     *
     * @param readAt when the store gave it, or when the next read was put off with the clock before that
     * @param waitingSince when it was read or, after a refresh that didn't replace it, when that happened
     * @param pause how long after that a refresh is due
     * @param failing whether the last refresh failed
     */
    record Schedule(Instant readAt, Instant waitingSince, Duration pause, boolean failing) { }
}
