/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.jspecify.annotations.Nullable;

/** Says when an executor's refresh by time is due. */
final class RefreshTimer {

    private final @Nullable Duration interval;
    private final Clock clock;
    private volatile @Nullable Instant waitingSince;

    /** A timer that is never due when there is no interval. */
    RefreshTimer(@Nullable Duration interval, Clock clock) {
        this.interval = interval;
        this.clock = clock;
    }

    /** Starts waiting from the moment the store answered with the current version. */
    void restart(Instant fetchedAt) {
        waitingSince = fetchedAt;
    }

    /** Starts waiting from now, after a refresh that was due failed. */
    void postpone() {
        waitingSince = clock.instant();
    }

    boolean isDue() {
        Instant since = waitingSince;
        return interval != null && since != null
                && Duration.between(since, clock.instant()).compareTo(interval) >= 0;
    }
}
