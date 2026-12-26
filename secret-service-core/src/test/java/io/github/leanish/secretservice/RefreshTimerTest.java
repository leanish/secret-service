/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.leanish.secretservice.RefreshTimer.Schedule;

class RefreshTimerTest {

    private static final Duration MILLISECOND = Duration.ofMillis(1);

    private final TestClock clock = new TestClock();
    private Schedule schedule = new Schedule(clock.instant(), clock.instant(), Duration.ZERO, false);

    @ParameterizedTest
    @CsvSource({"0, PT10M", "0.5, PT9M51.6828S", "0.9, PT9M32.3694S", "0.99, PT9M4.7382S", "0.999, PT9M"})
    void isDueAtAMomentThatIsMoreLikelyCloserToTheEnd(double random, Duration expected) {
        RefreshTimer timer = read(new RefreshPolicy(Duration.ofMinutes(10), true, Duration.ZERO), random);

        clock.advance(expected.minus(MILLISECOND));
        assertThat(timer.isDue(schedule)).isFalse();
        clock.advance(MILLISECOND);
        assertThat(timer.isDue(schedule)).isTrue();
    }

    @Test
    void isDueWhenTheIntervalPassesIfItIsNotAhead() {
        RefreshTimer timer = read(new RefreshPolicy(Duration.ofMinutes(10), false, Duration.ZERO), 0.999);

        clock.advance(Duration.ofMinutes(10).minus(MILLISECOND));
        assertThat(timer.isDue(schedule)).isFalse();
        assertThat(timer.isUsable(schedule)).isTrue();
        clock.advance(MILLISECOND);
        assertThat(timer.isDue(schedule)).isTrue();
        assertThat(timer.isUsable(schedule)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"PT5M, PT30S", "PT10M, PT1M", "PT24H, PT1M"})
    void triesAgainAfterATenthOfTheIntervalOrAMinute(Duration interval, Duration expected) {
        RefreshTimer timer = read(new RefreshPolicy(interval, false, interval.plusHours(1)), 0);
        clock.advance(interval);

        schedule = timer.retryingLater(schedule, true);

        clock.advance(expected.minus(MILLISECOND));
        assertThat(timer.isDue(schedule)).isFalse();
        clock.advance(MILLISECOND);
        assertThat(timer.isDue(schedule)).isTrue();
        assertThat(timer.isUsable(schedule)).isTrue();
    }

    @Test
    void isDueAsSoonAsTheVersionCannotBeUsedAnyMore() {
        RefreshTimer timer = read(new RefreshPolicy(Duration.ofMinutes(10), false, Duration.ofMinutes(10).plusSeconds(20)), 0);
        clock.advance(Duration.ofMinutes(10));
        schedule = timer.retryingLater(schedule, true);

        clock.advance(Duration.ofSeconds(20).minus(MILLISECOND));
        assertThat(timer.isDue(schedule)).isFalse();
        assertThat(timer.isUsable(schedule)).isTrue();
        clock.advance(MILLISECOND);
        assertThat(timer.isDue(schedule)).isTrue();
        assertThat(timer.isUsable(schedule)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"PT0S", "PT59M", "PT1H"})
    void hasNoMarginWhenTheMaximumAgeIsNotLongerThanTheInterval(Duration maxAge) {
        RefreshTimer timer = read(new RefreshPolicy(Duration.ofHours(1), false, maxAge), 0);
        clock.advance(Duration.ofHours(1).minus(MILLISECOND));
        assertThat(timer.isUsable(schedule)).isTrue();
        clock.advance(MILLISECOND);

        schedule = timer.retryingLater(schedule, true);

        assertThat(timer.isUsable(schedule)).isFalse();
    }

    @Test
    void doesNotAllowMoreThanTheIntervalWhenTheRetryIsNotForAFailure() {
        RefreshTimer timer = read(new RefreshPolicy(Duration.ofMinutes(10), false, Duration.ofHours(1)), 0);
        clock.advance(Duration.ofMinutes(10).minus(MILLISECOND));
        schedule = timer.retryingLater(schedule, false);
        assertThat(timer.isDue(schedule)).isFalse();

        clock.advance(MILLISECOND);

        assertThat(timer.isDue(schedule)).isTrue();
        assertThat(timer.isUsable(schedule)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"PT10M", "PT2562047788015215H30M7S"})
    void isDueAtOnceButUsableWhenTheClockGoesBack(Duration interval) {
        RefreshTimer timer = read(new RefreshPolicy(interval, true, Duration.ZERO), 0);
        assertThat(timer.isDue(schedule)).isFalse();

        clock.advance(MILLISECOND.negated());

        assertThat(timer.isDue(schedule)).isTrue();
        assertThat(timer.isUsable(schedule)).isTrue();
    }

    @Test
    void isDueAtOnceWhenTheClockGoesBackToBeforeTheLastFailure() {
        RefreshTimer timer = read(new RefreshPolicy(Duration.ofMinutes(10), false, Duration.ofHours(1)), 0);
        clock.advance(Duration.ofMinutes(20));
        schedule = timer.retryingLater(schedule, true);

        clock.advance(MILLISECOND.negated());
        assertThat(timer.isDue(schedule)).isTrue();
        schedule = timer.retryingLater(schedule, true);

        clock.advance(Duration.ofMinutes(40));
        assertThat(timer.isUsable(schedule)).isTrue();
        clock.advance(MILLISECOND);
        assertThat(timer.isUsable(schedule)).isFalse();
    }

    @Test
    void isNeverDueWithoutAnInterval() {
        RefreshTimer timer = read(new RefreshPolicy(null, true, Duration.ZERO), 0.5);

        clock.advance(Duration.ofDays(10_000));

        assertThat(timer.isDue(schedule)).isFalse();
        assertThat(timer.isUsable(schedule)).isTrue();
    }

    @Test
    void takesTheLongestDurations() {
        Duration longest = Duration.ofSeconds(Long.MAX_VALUE);
        RefreshTimer timer = read(new RefreshPolicy(longest, true, longest), 0.999);

        clock.advance(Duration.ofDays(10_000));

        assertThat(timer.isDue(schedule)).isFalse();
    }

    private RefreshTimer read(RefreshPolicy policy, double random) {
        RefreshTimer timer = new RefreshTimer(policy, clock, () -> random);
        schedule = timer.startingAt(clock.instant());
        return timer;
    }
}
