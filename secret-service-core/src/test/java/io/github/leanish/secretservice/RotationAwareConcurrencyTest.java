/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.leanish.secretservice.Scenario.Rejected;

@Timeout(30)
class RotationAwareConcurrencyTest {

    private final Scenario scenario = new Scenario();
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private SecretExecutor<SimpleSecret> executor;

    @BeforeEach
    void holdV1() throws Exception {
        scenario.rotate();
        executor = scenario.rotationAware();
        executor.run(Scenario.rejecting());
        scenario.takeLog();
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    void manyRejectionsShareOneRecovery() throws Exception {
        scenario.rotate();
        int runs = 50;
        CyclicBarrier allRejected = new CyclicBarrier(runs);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < runs; i++) {
            results.add(threads.submit(() -> executor.run(secret -> {
                if (secret.getSecret().equals("v1")) {
                    allRejected.await();
                    throw new Rejected("v1");
                }
                return secret.getSecret();
            })));
        }

        for (Future<String> result : results) {
            assertThat(result.get()).isEqualTo("v2");
        }
        assertThat(scenario.currentFetches()).isEqualTo(2);
        assertThat(scenario.takeLog()).filteredOn(event -> event.startsWith("notify")).containsExactly("notify v2");
    }

    @Test
    void aLateRejectionRetriesWithTheVersionThatReplacedItsOwn() throws Exception {
        Steps late = new Steps();
        Future<String> lateRun = start(late);
        late.onV1.awaitStart();
        scenario.rotate();
        executor.run(Scenario.rejecting("v1"));
        scenario.takeLog();

        late.onV1.accepted.complete(false);
        late.afterV1.accepted.complete(true);

        assertThat(lateRun.get()).isEqualTo("v2");
        assertThat(scenario.takeLog()).containsExactly("cachedFailure v1", "cachedSuccess v2");
        assertThat(scenario.currentFetches()).isEqualTo(2);
    }

    @Test
    void aLateRejectionThatAlsoRejectsTheReplacementDropsIt() throws Exception {
        Steps late = new Steps();
        Future<String> lateRun = start(late);
        late.onV1.awaitStart();
        scenario.rotate();
        executor.run(Scenario.rejecting("v1"));
        scenario.takeLog();

        late.onV1.accepted.complete(false);
        late.afterV1.accepted.complete(false);

        assertThatThrownBy(lateRun::get).hasCauseInstanceOf(Rejected.class);
        assertThat(scenario.takeLog()).containsExactly("cachedFailure v1", "cachedFailure v2");
        executor.run(Scenario.rejecting());
        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2");
    }

    @Test
    void aRecoveryAdoptsNothingAfterARefresh() throws Exception {
        scenario.rotate();
        Steps steps = new Steps();
        Future<String> run = start(steps);
        steps.onV1.accepted.complete(false);
        steps.afterV1.awaitStart();

        executor.updateLatest();
        steps.afterV1.accepted.complete(true);

        assertThat(run.get()).isEqualTo("v2");
        assertThat(scenario.takeLog()).containsExactly("cachedFailure v1", "latestRetrieved");
        executor.run(Scenario.rejecting());
        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2", "notify v2");
    }

    @Test
    void aRejectionAfterARefreshReadsTheCurrentVersion() throws Exception {
        scenario.rotate();
        Steps steps = new Steps();
        Future<String> run = start(steps);
        steps.onV1.awaitStart();

        executor.updateLatest();
        steps.onV1.accepted.complete(false);
        steps.afterV1.accepted.complete(true);

        assertThat(run.get()).isEqualTo("v2");
        assertThat(scenario.takeLog()).containsExactly(
                "cachedFailure v1", "latestRetrieved", "freshSuccess v2", "notify v2");
        assertThat(scenario.currentFetches()).isEqualTo(2);
    }

    @Test
    void aRejectionAfterADueRefreshDoesNotJoinTheRecoveryFromBeforeIt() throws Exception {
        executor = scenario.rotationAware(service -> service.refreshInterval(Duration.ofMinutes(5)));
        executor.run(Scenario.rejecting());
        scenario.rotate();
        Steps early = new Steps();
        Steps late = new Steps();
        Steps refreshing = new Steps();
        Future<String> earlyRun = start(early);
        Future<String> lateRun = start(late);
        late.onV1.awaitStart();
        rejectV1AndReachV2(early);

        scenario.rotate();
        scenario.clock().advance(Duration.ofMinutes(5));
        Future<String> refreshingRun = start(refreshing);
        refreshing.afterV1.awaitStart();
        late.onV1.accepted.complete(false);
        late.afterV1.accepted.complete(true);

        assertThat(lateRun.get()).isEqualTo("v3");
        early.afterV1.accepted.complete(true);
        refreshing.afterV1.accepted.complete(true);
        assertThat(earlyRun.get()).isEqualTo("v2");
        assertThat(refreshingRun.get()).isEqualTo("v3");
        executor.run(Scenario.rejecting());
        assertThat(scenario.takeLog()).endsWith("cachedSuccess v3");
    }

    @Test
    void aSuccessWinsOverAnEarlierFailureOfTheSameRecovery() throws Exception {
        scenario.rotate();
        Steps failing = new Steps();
        Steps succeeding = new Steps();
        Future<String> failingRun = start(failing);
        Future<String> succeedingRun = start(succeeding);
        rejectV1AndReachV2(failing, succeeding);

        failing.afterV1.accepted.complete(false);
        assertThatThrownBy(failingRun::get).hasCauseInstanceOf(Rejected.class);
        succeeding.afterV1.accepted.complete(true);

        assertThat(succeedingRun.get()).isEqualTo("v2");
        assertThatV2IsHeldAndNotifiedOnce();
    }

    @Test
    void aSuccessWinsOverALaterFailureOfTheSameRecovery() throws Exception {
        scenario.rotate();
        Steps failing = new Steps();
        Steps succeeding = new Steps();
        Future<String> failingRun = start(failing);
        Future<String> succeedingRun = start(succeeding);
        rejectV1AndReachV2(failing, succeeding);

        succeeding.afterV1.accepted.complete(true);
        assertThat(succeedingRun.get()).isEqualTo("v2");
        failing.afterV1.accepted.complete(false);

        assertThatThrownBy(failingRun::get).hasCauseInstanceOf(Rejected.class);
        assertThatV2IsHeldAndNotifiedOnce();
    }

    @Test
    void aLateSuccessAdoptsNothingAfterAFailureAndARefresh() throws Exception {
        scenario.rotate();
        Steps failing = new Steps();
        Steps succeeding = new Steps();
        Future<String> failingRun = start(failing);
        Future<String> succeedingRun = start(succeeding);
        rejectV1AndReachV2(failing, succeeding);
        failing.afterV1.accepted.complete(false);
        assertThatThrownBy(failingRun::get).hasCauseInstanceOf(Rejected.class);

        executor.updateLatest();
        succeeding.afterV1.accepted.complete(true);

        assertThat(succeedingRun.get()).isEqualTo("v2");
        assertThat(scenario.takeLog()).filteredOn(event -> event.startsWith("freshSuccess")).isEmpty();
    }

    @Test
    void aRejectionAfterAFailedRecoveryReadsAgain() throws Exception {
        Steps late = new Steps();
        Future<String> lateRun = start(late);
        late.onV1.awaitStart();
        assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1"))).isInstanceOf(Rejected.class);
        assertThat(scenario.currentFetches()).isEqualTo(2);

        scenario.rotate();
        late.onV1.accepted.complete(false);
        late.afterV1.accepted.complete(true);

        assertThat(lateRun.get()).isEqualTo("v2");
        assertThat(scenario.currentFetches()).isEqualTo(3);
    }

    @Test
    void aFailedRecoveryFromNothingHeldIsNotJoinedLater() throws Exception {
        Steps first = new Steps();
        Steps second = new Steps();
        Future<String> firstRun = start(first);
        Future<String> secondRun = start(second);
        first.onV1.awaitStart();
        second.onV1.awaitStart();
        executor.updateLatest();
        first.onV1.accepted.complete(false);
        assertThatThrownBy(firstRun::get).hasCauseInstanceOf(Rejected.class);

        scenario.rotate();
        second.onV1.accepted.complete(false);
        second.afterV1.accepted.complete(true);

        assertThat(secondRun.get()).isEqualTo("v2");
        assertThat(scenario.currentFetches()).isEqualTo(3);
    }

    @Test
    void aNewerRecoverySupersedesTheOneThatLeftNothingHeld() throws Exception {
        scenario.rotate();
        Steps failing = new Steps();
        Steps succeeding = new Steps();
        Steps late = new Steps();
        Future<String> failingRun = start(failing);
        Future<String> succeedingRun = start(succeeding);
        Future<String> lateRun = start(late);
        late.onV1.awaitStart();
        rejectV1AndReachV2(failing, succeeding);
        failing.afterV1.accepted.complete(false);
        assertThatThrownBy(failingRun::get).hasCauseInstanceOf(Rejected.class);
        scenario.rotate();
        late.onV1.accepted.complete(false);
        late.afterV1.awaitStart();

        succeeding.afterV1.accepted.complete(true);
        assertThat(succeedingRun.get()).isEqualTo("v2");
        late.afterV1.accepted.complete(true);

        assertThat(lateRun.get()).isEqualTo("v3");
        assertThat(scenario.takeLog()).filteredOn(event -> event.startsWith("notify")).containsExactly("notify v3");
        executor.run(Scenario.rejecting());
        assertThat(scenario.takeLog()).containsExactly("cachedSuccess v3");
    }

    @Test
    void aFailureOfAnOldRecoveryLeavesTheNewerOneToOthers() throws Exception {
        scenario.rotate();
        Steps first = new Steps();
        Steps second = new Steps();
        Steps late = new Steps();
        Steps later = new Steps();
        Future<String> firstRun = start(first);
        Future<String> secondRun = start(second);
        Future<String> lateRun = start(late);
        Future<String> laterRun = start(later);
        late.onV1.awaitStart();
        later.onV1.awaitStart();
        rejectV1AndReachV2(first, second);
        first.afterV1.accepted.complete(false);
        assertThatThrownBy(firstRun::get).hasCauseInstanceOf(Rejected.class);
        late.onV1.accepted.complete(false);
        late.afterV1.awaitStart();

        second.afterV1.accepted.complete(false);
        assertThatThrownBy(secondRun::get).hasCauseInstanceOf(Rejected.class);
        later.onV1.accepted.complete(false);
        later.afterV1.awaitStart();

        assertThat(scenario.currentFetches()).isEqualTo(3);
        late.afterV1.accepted.complete(true);
        later.afterV1.accepted.complete(true);
        assertThat(lateRun.get()).isEqualTo("v2");
        assertThat(laterRun.get()).isEqualTo("v2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT4M", "PT-1H"})
    void aReadThatIsParsedLateDoesNotMoveTheRefresh(Duration untilTheSecondRead) throws Exception {
        CountDownLatch parsing = new CountDownLatch(1);
        CountDownLatch parseOn = new CountDownLatch(1);
        SecretExecutor<SlowlyParsed> slow = scenario.serviceBuilder().refreshInterval(Duration.ofMinutes(5)).build()
                .executorBuilderFor(Scenario.PROPERTY, SlowlyParsed.class)
                .withAutoUpdateOn(Rejected.class)
                .build();
        SlowlyParsed.onNextParse(() -> {
            parsing.countDown();
            await(parseOn);
        });
        Future<String> firstRead = threads.submit(() -> slow.run(SlowlyParsed::secret));
        await(parsing);
        scenario.clock().advance(untilTheSecondRead);
        slow.run(SlowlyParsed::secret);
        int fetches = scenario.currentFetches();

        parseOn.countDown();
        firstRead.get();

        scenario.clock().advance(Duration.ofMinutes(4));
        slow.run(SlowlyParsed::secret);
        assertThat(scenario.currentFetches()).isEqualTo(fetches);
        scenario.clock().advance(Duration.ofMinutes(1));
        slow.run(SlowlyParsed::secret);
        assertThat(scenario.currentFetches()).isEqualTo(fetches + 1);
    }

    @Test
    void aFirstUseRejectedLateRetriesWithWhatAnotherRunHolds() throws Exception {
        scenario.rotate();
        executor.updateLatest();
        Steps late = new Steps();
        Future<String> lateRun = start(late);
        late.afterV1.awaitStart();
        executor.run(Scenario.rejecting("v2"));
        scenario.takeLog();

        late.afterV1.accepted.complete(false);
        late.onV1.accepted.complete(true);

        assertThat(lateRun.get()).isEqualTo("v1");
        assertThat(scenario.takeLog()).containsExactly("freshFailure v2", "cachedSuccess v1");
        assertThat(scenario.previousFetches()).isEqualTo(1);
    }

    @Test
    void theOthersInAFailedRecoveryGetTheirOwnExceptions() throws Exception {
        scenario.store().remove(Scenario.SECRET);
        int runs = 10;
        CyclicBarrier allRejected = new CyclicBarrier(runs);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < runs; i++) {
            results.add(threads.submit(() -> executor.run(secret -> {
                allRejected.await();
                throw new Rejected(Thread.currentThread().getName());
            })));
        }

        List<Throwable> suppressed = new ArrayList<>();
        for (Future<String> result : results) {
            try {
                result.get();
            } catch (ExecutionException e) {
                assertThat(e.getCause()).isInstanceOf(Rejected.class);
                suppressed.addAll(List.of(e.getCause().getSuppressed()));
            }
        }
        assertThat(suppressed).hasSize(runs).doesNotHaveDuplicates();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private Future<String> start(Steps steps) {
        return threads.submit(() -> executor.run(steps::use));
    }

    private static void rejectV1AndReachV2(Steps... runs) {
        for (Steps run : runs) {
            run.onV1.awaitStart();
        }
        for (Steps run : runs) {
            run.onV1.accepted.complete(false);
        }
        for (Steps run : runs) {
            run.afterV1.awaitStart();
        }
    }

    private void assertThatV2IsHeldAndNotifiedOnce() throws Rejected {
        assertThat(scenario.takeLog()).filteredOn(event -> event.startsWith("notify")).containsExactly("notify v2");
        executor.run(Scenario.rejecting());
        assertThat(scenario.takeLog()).containsExactly("cachedSuccess v2");
        assertThat(scenario.currentFetches()).isEqualTo(2);
    }

    /** An action whose attempts with each version wait until the test lets them end, as a success or a rejection. */
    private static final class Steps {

        private final Step onV1 = new Step();
        private final Step afterV1 = new Step();

        String use(SimpleSecret secret) throws Rejected {
            Step step = secret.getSecret().equals("v1") ? onV1 : afterV1;
            step.started.countDown();
            if (step.accepted.join()) {
                return secret.getSecret();
            }
            throw new Rejected(secret.getSecret());
        }
    }

    private static final class Step {

        private final CountDownLatch started = new CountDownLatch(1);
        private final CompletableFuture<Boolean> accepted = new CompletableFuture<>();

        void awaitStart() {
            await(started);
        }
    }

    /** A secret whose parsing a test can hold up. */
    record SlowlyParsed(String secret) {

        private static final AtomicReference<Runnable> NEXT_PARSE = new AtomicReference<>(() -> { });

        SlowlyParsed {
            NEXT_PARSE.getAndSet(() -> { }).run();
        }

        static void onNextParse(Runnable step) {
            NEXT_PARSE.set(step);
        }
    }
}
