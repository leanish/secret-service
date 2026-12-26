/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MomentTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "both agree,                    PT5M,   PT5M, PT5M",
            "the date went back,            PT-2H,  PT5M, PT5M",
            "the machine was suspended,     PT8H,   PT5M, PT8H",
            "the date went back at once,    PT-2H,  PT0S, PT0S"})
    void measuresTheLongerTime(String what, Duration byDate, Duration byNanoTime, Duration expected) {
        Moment earlier = new Moment(Instant.parse("2026-06-01T12:00:00Z"), 7);
        Moment later = new Moment(earlier.date().plus(byDate), 7 + byNanoTime.toNanos());

        assertThat(later.since(earlier)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"-5, 5, PT0.00000001S", "9223372036854775807, -9223372036854775808, PT0.000000001S"})
    void takesAnyNanoTime(long before, long after, Duration expected) {
        assertThat(new Moment(Instant.EPOCH, after).since(new Moment(Instant.EPOCH, before))).isEqualTo(expected);
    }
}
