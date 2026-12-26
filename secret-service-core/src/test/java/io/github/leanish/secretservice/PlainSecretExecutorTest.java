/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.github.leanish.secretservice.Scenario.Rejected;

@Timeout(30)
class PlainSecretExecutorTest {

    private static final Duration FIVE_MINUTES = Duration.ofMinutes(5);
    private static final Duration ONE_MILLISECOND = Duration.ofMillis(1);

    private final Scenario scenario = new Scenario();

    @Test
    void readsTheCurrentVersionOnceAndHoldsIt() throws Exception {
        scenario.rotate();
        SecretExecutor<SimpleSecret> executor = scenario.plain();

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v1", "notify v1");

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        assertThat(scenario.takeLog()).containsExactly("cachedSuccess v1");
        assertThat(scenario.currentFetches()).isEqualTo(1);
    }

    @Test
    void reportsTheHeldVersionBeforeTheActionRuns() {
        SecretExecutor<SimpleSecret> executor = holdingV1(scenario.plain());

        List<String> logDuringTheAction = executor.run(secret -> scenario.takeLog());

        assertThat(logDuringTheAction).containsExactly("cachedSuccess v1");
    }

    @Test
    void refreshesAtOnce() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(scenario.plain());
        scenario.rotate();

        executor.updateLatest();
        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2", "notify v2");

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
        assertThat(scenario.takeLog()).containsExactly("cachedSuccess v2");

        executor.updateLatest();
        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "cachedSuccess v2");
        assertThat(scenario.currentFetches()).isEqualTo(3);
    }

    @Test
    void failsWithoutACurrentVersion() {
        SecretExecutor<SimpleSecret> executor = scenario.plain();

        assertThatThrownBy(() -> executor.run(secret -> secret)).isInstanceOf(UnknownSecretException.class);
        assertThatThrownBy(executor::updateLatest).isInstanceOf(UnknownSecretException.class);
        assertThat(scenario.takeLog()).isEmpty();
    }

    @Test
    void neverRetriesTheAction() {
        scenario.rotate();
        scenario.rotate();
        SecretExecutor<SimpleSecret> executor = scenario.plain();
        List<String> used = new ArrayList<>();

        assertThatThrownBy(() -> executor.run(secret -> {
            used.add(secret.getSecret());
            throw new Rejected("v2");
        })).isInstanceOf(Rejected.class);

        assertThat(used).containsExactly("v2");
        assertThat(scenario.previousFetches()).isZero();
    }

    @Test
    void notifiesOnlyWhenTheContentChanges() {
        SecretExecutor<SimpleSecret> executor = holdingV1(scenario.plain());
        scenario.store().rotate(Scenario.SECRET, "{\"secret\": \"v1\"}");

        executor.updateLatest();

        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2");
    }

    @Test
    void readsOnceForManyFirstRuns() throws Exception {
        scenario.rotate();
        SecretExecutor<SimpleSecret> executor = scenario.plain();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(20)) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                results.add(threads.submit(() -> {
                    start.await();
                    return executor.run(Scenario.rejecting());
                }));
            }
            start.countDown();
            for (Future<String> result : results) {
                assertThat(result.get()).isEqualTo("v1");
            }
        }

        assertThat(scenario.currentFetches()).isEqualTo(1);
        assertThat(scenario.takeLog()).filteredOn(event -> event.startsWith("notify")).hasSize(1);
    }

    @Test
    void reportsAFailingUpdateListenerAndKeepsTheVersion() {
        scenario.rotate();
        SecretExecutor<SimpleSecret> executor = scenario.serviceBuilder().build()
                .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                .withUpdateListener(secret -> {
                    throw new IllegalArgumentException("could not install " + secret.getSecret());
                })
                .build();

        executor.updateLatest();

        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v1",
                "updateListenerFailure " + Scenario.SECRET + " " + IllegalArgumentException.class.getName());
        assertThat(executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("v1");
    }

    @Test
    void refusesToBeUsedByItsOwnUpdateListener() {
        scenario.rotate();
        AtomicReference<SecretExecutor<SimpleSecret>> self = new AtomicReference<>();
        List<Throwable> failures = new ArrayList<>();
        self.set(scenario.serviceBuilder().build().executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                .withUpdateListener(secret -> {
                    failures.add(catchThrowable(() -> self.get().run(used -> used)));
                    failures.add(catchThrowable(() -> self.get().updateLatest()));
                })
                .build());

        self.get().updateLatest();

        assertThat(failures).hasSize(2).hasOnlyElementsOfType(IllegalStateException.class);
    }

    private SecretExecutor<SimpleSecret> holdingV1(SecretExecutor<SimpleSecret> executor) {
        scenario.rotate();
        assertThat(executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("v1");
        scenario.takeLog();
        return executor;
    }

    @Nested
    class RefreshingByTime {

        private final SecretExecutor<SimpleSecret> executor =
                holdingV1(scenario.plain(service -> service.refreshInterval(FIVE_MINUTES).refreshAhead(false)));

        @Test
        void readsAgainOnceTheIntervalHasPassed() {
            scenario.clock().advance(FIVE_MINUTES.minus(ONE_MILLISECOND));
            use();
            assertThat(scenario.currentFetches()).isEqualTo(1);

            scenario.clock().advance(ONE_MILLISECOND);
            use();
            use();
            assertThat(scenario.currentFetches()).isEqualTo(2);

            scenario.clock().advance(FIVE_MINUTES.minus(ONE_MILLISECOND));
            use();
            assertThat(scenario.currentFetches()).isEqualTo(2);

            scenario.clock().advance(ONE_MILLISECOND);
            use();
            assertThat(scenario.currentFetches()).isEqualTo(3);
        }

        @Test
        void runsWithTheNewVersion() {
            scenario.rotate();
            scenario.clock().advance(FIVE_MINUTES);

            assertThat(use()).isEqualTo("v2");

            assertThat(scenario.takeLog()).containsExactly(
                    "latestRetrieved", "freshSuccess v2", "notify v2", "cachedSuccess v2");
        }

        @Test
        void countsFromAnExplicitRefresh() {
            scenario.clock().advance(FIVE_MINUTES.minus(ONE_MILLISECOND));
            executor.updateLatest();

            scenario.clock().advance(ONE_MILLISECOND);
            use();

            assertThat(scenario.currentFetches()).isEqualTo(2);
        }

        @Test
        void keepsTheVersionWhenTheStoreFails() {
            scenario.clock().advance(FIVE_MINUTES);
            scenario.store().failNext(Scenario.SECRET, new IllegalStateException("throttled"));

            assertThat(use()).isEqualTo("v1");

            assertThat(scenario.takeLog()).containsExactly(
                    "timedRefreshFailure " + Scenario.SECRET + " " + IllegalStateException.class.getName(),
                    "cachedSuccess v1");
        }

        @Test
        void waitsATenthOfTheIntervalAfterAFailure() {
            scenario.clock().advance(FIVE_MINUTES);
            scenario.store().failNext(Scenario.SECRET, new IllegalStateException("throttled"));
            use();

            scenario.clock().advance(FIVE_MINUTES.dividedBy(10).minus(ONE_MILLISECOND));
            for (int i = 0; i < 1_000; i++) {
                use();
            }
            assertThat(scenario.currentFetches()).isEqualTo(2);

            scenario.clock().advance(ONE_MILLISECOND);
            use();
            assertThat(scenario.currentFetches()).isEqualTo(3);
        }

        @Test
        void readsOnceForManyRunsThatFindItDue() throws Exception {
            scenario.clock().advance(FIVE_MINUTES);
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService threads = Executors.newFixedThreadPool(20)) {
                List<Future<String>> results = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    results.add(threads.submit(() -> {
                        start.await();
                        return use();
                    }));
                }
                start.countDown();
                for (Future<String> result : results) {
                    assertThat(result.get()).isEqualTo("v1");
                }
            }

            assertThat(scenario.currentFetches()).isEqualTo(2);
        }

        @Test
        void isOverriddenPerExecutor() {
            scenario.takeLog();
            SecretExecutor<SimpleSecret> hourly = scenario.serviceBuilder().refreshInterval(FIVE_MINUTES).build()
                    .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                    .withRefreshInterval(Duration.ofHours(1))
                    .build();
            hourly.run(secret -> secret);
            int before = scenario.currentFetches();

            scenario.clock().advance(FIVE_MINUTES);
            hourly.run(secret -> secret);
            assertThat(scenario.currentFetches()).isEqualTo(before);

            scenario.clock().advance(Duration.ofMinutes(55));
            hourly.run(secret -> secret);
            assertThat(scenario.currentFetches()).isEqualTo(before + 1);
        }

        private String use() {
            return executor.run(SimpleSecret::getSecret);
        }
    }

    @Nested
    class ReusingAnswers {

        private static final Duration HALF_A_MINUTE = Duration.ofSeconds(30);

        private final SecretExecutor<SimpleSecret> executor =
                scenario.plain(service -> service.minRefetchInterval(HALF_A_MINUTE));

        @Test
        void callsTheStoreAgainOnceTheIntervalHasPassed() {
            holdingV1(executor);
            scenario.rotate();

            scenario.clock().advance(Duration.ofSeconds(20));
            executor.updateLatest();
            scenario.clock().advance(Duration.ofSeconds(10).minus(ONE_MILLISECOND));
            executor.updateLatest();
            assertThat(scenario.currentFetches()).isEqualTo(1);
            assertThat(executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("v1");

            scenario.clock().advance(ONE_MILLISECOND);
            executor.updateLatest();
            assertThat(scenario.currentFetches()).isEqualTo(2);
            assertThat(executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("v2");
        }

        @Test
        void followsAClockThatJumps() {
            holdingV1(executor);

            scenario.clock().advance(Duration.ofHours(-1));
            executor.updateLatest();
            assertThat(scenario.currentFetches()).isEqualTo(1);

            scenario.clock().advance(Duration.ofHours(2));
            executor.updateLatest();
            assertThat(scenario.currentFetches()).isEqualTo(2);
        }

        @Test
        void givesEachCallerItsOwnExceptionForOneFailure() throws Exception {
            scenario.store().failNext(Scenario.SECRET, new IllegalStateException("throttled"));

            Set<Throwable> failures = failuresOfManyRefreshes();

            assertThat(failures).hasSize(100);
            assertThat(failures).filteredOn(IllegalStateException.class::isInstance).hasSize(1);
            assertThat(failures).filteredOn(SecretStoreException.class::isInstance).hasSize(99)
                    .allSatisfy(failure -> assertThat(failure).hasMessageContaining(Scenario.SECRET)
                            .cause().isInstanceOf(RedactedException.class)
                            .hasMessage(IllegalStateException.class.getName()));
            assertThat(scenario.currentFetches()).isEqualTo(1);
        }

        @Test
        void givesEachCallerItsOwnExceptionForOneAbsence() throws Exception {
            Set<Throwable> failures = failuresOfManyRefreshes();

            assertThat(failures).hasSize(100).hasOnlyElementsOfType(UnknownSecretException.class);
            assertThat(scenario.currentFetches()).isEqualTo(1);
        }

        private Set<Throwable> failuresOfManyRefreshes() throws Exception {
            Set<Throwable> failures = Collections.newSetFromMap(new IdentityHashMap<>());
            try (ExecutorService threads = Executors.newFixedThreadPool(20)) {
                List<Future<Throwable>> results = new ArrayList<>();
                for (int i = 0; i < 100; i++) {
                    results.add(threads.submit(() -> catchThrowable(executor::updateLatest)));
                }
                for (Future<Throwable> result : results) {
                    failures.add(result.get());
                }
            }
            return failures;
        }
    }
}
