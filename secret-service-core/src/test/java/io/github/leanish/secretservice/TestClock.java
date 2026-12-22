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

/** Stands still until a test moves it. */
final class TestClock extends Clock {

    private volatile Instant now = Instant.parse("2026-06-01T12:00:00Z");
    private volatile Runnable beforeNextReading = () -> { };

    void advance(Duration by) {
        now = now.plus(by);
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
