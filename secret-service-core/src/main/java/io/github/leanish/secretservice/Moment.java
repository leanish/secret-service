/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Duration;
import java.time.Instant;

/**
 * A moment, to measure how long ago it was.
 *
 * @param date what the service's clock said
 * @param nanoTime what {@link System#nanoTime()} said
 */
record Moment(Instant date, long nanoTime) {

    /**
     * The longer of the times that the two sources measured: the date can go back, and {@code nanoTime} can stop while the
     * machine is suspended.
     */
    Duration since(Moment earlier) {
        Duration byDate = Duration.between(earlier.date, date);
        Duration byNanoTime = Duration.ofNanos(nanoTime - earlier.nanoTime);
        return byDate.compareTo(byNanoTime) > 0 ? byDate : byNanoTime;
    }
}
