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

import io.github.leanish.secretservice.StoreFetcher.Answer;

/** Says when an executor's refresh by time is due. */
final class RefreshTimer {

    private final @Nullable Duration interval;
    private final Clock clock;
    private volatile @Nullable Instant waitingSince;
    /** The order of the answer that restarted this. Only used while holding this object's monitor. */
    private long lastOrder;

    /** A timer that is never due when there is no interval. */
    RefreshTimer(@Nullable Duration interval, Clock clock) {
        this.interval = interval;
        this.clock = clock;
    }

    /**
     * Starts waiting from the moment the store gave this answer, unless a newer one already restarted this. Runs that read
     * at the same time may get here in another order, after spending their time on parsing.
     */
    synchronized void restart(Answer current) {
        if (current.order() > lastOrder) {
            lastOrder = current.order();
            waitingSince = current.fetchedAt();
        }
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
