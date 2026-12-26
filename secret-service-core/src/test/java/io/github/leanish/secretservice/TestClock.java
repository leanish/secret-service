/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** The date and {@link System#nanoTime()}, which stand still until a test moves them. */
final class TestClock extends Clock {

    private volatile Instant now = Instant.parse("2026-06-01T12:00:00Z");
    // System.nanoTime() can overflow, so every test that advances this makes sure that nothing minds.
    private volatile long nanoTime = Long.MAX_VALUE;
    private volatile Runnable beforeNextReading = () -> { };

    void advance(Duration by) {
        moveDate(by);
        nanoTime += by.toNanos();
    }

    /** Moves only the date, as when someone sets it or the machine is suspended. */
    void moveDate(Duration by) {
        now = now.plus(by);
    }

    long nanoTime() {
        return nanoTime;
    }

    Moment moment() {
        return new Moment(instant(), nanoTime);
    }

    /** Does this once, on the reading thread, before the next reading. */
    void beforeNextReading(Runnable action) {
        beforeNextReading = action;
    }

    @Override
    public Instant instant() {
        Runnable action = beforeNextReading;
        beforeNextReading = () -> { };
        action.run();
        return now;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException();
    }
}
