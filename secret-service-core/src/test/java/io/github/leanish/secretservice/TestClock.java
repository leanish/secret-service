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
    private volatile boolean failsNext;

    void advance(Duration by) {
        now = now.plus(by);
    }

    /** Makes the next reading fail. */
    void failNext() {
        failsNext = true;
    }

    @Override
    public Instant instant() {
        if (failsNext) {
            failsNext = false;
            throw new IllegalStateException("the clock is broken");
        }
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
