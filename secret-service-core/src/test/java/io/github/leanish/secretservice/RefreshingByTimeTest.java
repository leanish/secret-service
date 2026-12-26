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
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What both kinds of executor do the same way when they refresh by time. */
@Timeout(30)
class RefreshingByTimeTest {

    private static final Duration INTERVAL = Duration.ofMinutes(10);
    private static final Duration MILLISECOND = Duration.ofMillis(1);

    private final Scenario scenario = new Scenario();
    private final SlowStore store = new SlowStore();
    private final ExecutorService threads = Executors.newCachedThreadPool();

    @AfterEach
    void stopThreads() {
        store.answer.countDown();
        threads.shutdownNow();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsAgainBeforeTheIntervalPasses(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder());
        scenario.rotate();

        scenario.clock().advance(INTERVAL.multipliedBy(9).dividedBy(10));
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        scenario.clock().advance(INTERVAL.dividedBy(10).minus(MILLISECOND));
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsOnceForANewVersion(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder());
        scenario.rotate();
        scenario.clock().advance(INTERVAL);

        executor.run(Scenario.rejecting());
        executor.run(Scenario.rejecting());

        assertThat(scenario.currentFetches()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void usesTheVersionForAnHourAfterReadingItWhileTheStoreFails(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder());
        scenario.clock().advance(INTERVAL);

        assertThat(runWithAFailingStore(executor)).isEqualTo("v1");
        assertThat(scenario.takeLog()).containsExactly(
                "timedRefreshFailure " + Scenario.SECRET + " " + IllegalStateException.class.getName(), "cachedSuccess v1");

        scenario.clock().advance(Duration.ofHours(1).minus(INTERVAL).minus(MILLISECOND));
        assertThat(runWithAFailingStore(executor)).isEqualTo("v1");
        scenario.takeLog();

        scenario.clock().advance(MILLISECOND);
        assertThatThrownBy(() -> runWithAFailingStore(executor)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> runWithAFailingStore(executor)).isInstanceOf(IllegalStateException.class);
        assertThat(scenario.takeLog()).containsExactly(
                "staleVersionDropped " + Scenario.SECRET + " " + IllegalStateException.class.getName());
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsAgainWhenTheIntervalPassesEvenIfTheDateGoesBack(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder().refreshAhead(false));
        scenario.rotate();

        scenario.clock().moveDate(Duration.ofHours(-2));
        scenario.clock().advance(INTERVAL.minus(MILLISECOND));
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");

        scenario.clock().advance(MILLISECOND);
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsAgainAfterTheMachineWasSuspended(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder().refreshAhead(false));
        scenario.rotate();

        scenario.clock().moveDate(INTERVAL);

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void usesTheVersionForAnHourWhileTheStoreFailsEvenIfTheDateGoesBack(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder());

        scenario.clock().moveDate(Duration.ofHours(-2));
        scenario.clock().advance(Duration.ofHours(1).minus(MILLISECOND));
        assertThat(runWithAFailingStore(executor)).isEqualTo("v1");
        scenario.clock().advance(MILLISECOND);
        assertThatThrownBy(() -> runWithAFailingStore(executor)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void logsAnOutageWithoutWhatTheStoreSays(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware,
                scenario.serviceBuilder().lifecycleListener(new SecretLifecycleListener() { }));
        List<LogRecord> logged = new ArrayList<>();

        try (LifecycleLog ignored = new LifecycleLog(logged::add)) {
            scenario.clock().advance(INTERVAL);
            runWithAFailingStore(executor);
            scenario.clock().advance(Duration.ofMinutes(1));
            runWithAFailingStore(executor);
            scenario.clock().advance(Duration.ofHours(1));
            assertThatThrownBy(() -> runWithAFailingStore(executor)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> runWithAFailingStore(executor)).isInstanceOf(IllegalStateException.class);
        }

        assertThat(logged).extracting(LogRecord::getLevel).containsExactly(Level.WARNING, Level.WARNING, Level.SEVERE);
        assertThat(logged).allSatisfy(entry -> {
            assertThat(entry.getMessage()).contains(Scenario.SECRET);
            assertThat(entry.getThrown()).isInstanceOf(RedactedException.class);
            assertThat(entry.getThrown().toString()).doesNotContain("throttled");
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failsOnceTheIntervalPassesWithoutAMaximumAge(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware,
                scenario.serviceBuilder().refreshAhead(false).maxAgeIfError(Duration.ZERO));

        scenario.clock().advance(INTERVAL.minus(MILLISECOND));
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        scenario.clock().advance(MILLISECOND);

        assertThatThrownBy(() -> runWithAFailingStore(executor)).isInstanceOf(IllegalStateException.class);
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theOthersGoOnWhileOneRefreshesAhead(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder().store(store));
        scenario.clock().advance(INTERVAL.minus(MILLISECOND));

        Future<String> refreshing = refreshSlowly(executor);

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        assertThat(refreshing).isNotDone();
        scenario.rotate();
        store.answer.countDown();
        assertThat(refreshing.get()).isEqualTo("v2");
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
        assertThat(scenario.currentFetches()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theOthersGoOnWhileOneRetriesAfterAFailure(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder().store(store));
        scenario.clock().advance(INTERVAL);
        runWithAFailingStore(executor);
        scenario.clock().advance(Duration.ofMinutes(1));

        Future<String> refreshing = refreshSlowly(executor);

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        assertThat(refreshing).isNotDone();
    }

    /** A version past its interval is only for a store that fails, not for one that is slow. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theOthersWaitOnceTheIntervalHasPassed(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder().store(store));
        scenario.clock().advance(INTERVAL);
        Future<String> refreshing = refreshSlowly(executor);

        Future<String> other = runUntilItWaits(executor);

        store.answer.countDown();
        assertThat(refreshing.get()).isEqualTo("v1");
        assertThat(other.get()).isEqualTo("v1");
        assertThat(scenario.currentFetches()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void refreshesEveryFiveMinutesByDefault(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(
                buildAsConfigured(rotationAware, scenario.serviceBuilder().refreshAhead(false)));
        scenario.rotate();

        scenario.clock().advance(Duration.ofMinutes(5).minus(MILLISECOND));
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        scenario.clock().advance(MILLISECOND);
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void neverRefreshesByTimeWithoutAnInterval(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(
                buildAsConfigured(rotationAware, scenario.serviceBuilder().withoutRefreshInterval()));
        scenario.rotate();

        scenario.clock().advance(Duration.ofDays(10_000));

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        assertThat(scenario.currentFetches()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theMaximumAgeCanBeChanged(boolean rotationAware) throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware,
                scenario.serviceBuilder().maxAgeIfError(Duration.ofMinutes(20)));
        scenario.store().remove(Scenario.SECRET);

        scenario.clock().advance(Duration.ofMinutes(20).minus(MILLISECOND));
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        scenario.clock().advance(MILLISECOND);

        assertThatThrownBy(() -> executor.run(Scenario.rejecting())).isInstanceOf(UnknownSecretException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nobodyUsesAnExpiredVersionWhileTheNewOneIsBeingTakenIn(boolean rotationAware) throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        SecretExecutor<SimpleSecret> executor = holdingV1(rotationAware, scenario.serviceBuilder()
                .maxAgeIfError(Duration.ZERO)
                .lifecycleListener(pausingAtTheSecondRead(read, goOn)));
        scenario.rotate();
        scenario.clock().advance(INTERVAL);
        Future<String> refreshing = threads.submit(() -> executor.run(Scenario.rejecting()));
        read.await();

        Future<String> other = runUntilItWaits(executor);

        goOn.countDown();
        assertThat(refreshing.get()).isEqualTo("v2");
        assertThat(other.get()).isEqualTo("v2");
    }

    @Test
    void theOthersKeepAWorkingVersionWhileANewerOneIsTried() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(true, scenario.serviceBuilder());
        scenario.rotate();
        scenario.clock().advance(INTERVAL.minus(MILLISECOND));

        String triedMeanwhile = executor.run(newer -> {
            assertThat(newer.getSecret()).isEqualTo("v2");
            return executor.run(Scenario.rejecting());
        });

        assertThat(triedMeanwhile).isEqualTo("v1");
        assertThat(scenario.currentFetches()).isEqualTo(2);
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
        assertThat(scenario.currentFetches()).isEqualTo(2);
    }

    @Test
    void keepsAWorkingVersionWhenTryingANewerOneFails() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(true, scenario.serviceBuilder());
        scenario.rotate();
        scenario.clock().advance(INTERVAL.minus(MILLISECOND));

        assertThatThrownBy(() -> executor.run(secret -> {
            throw new IllegalStateException("a timeout");
        })).hasMessage("a timeout");
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");

        scenario.clock().advance(MILLISECOND);
        assertThat(runWithAFailingStore(executor)).isEqualTo("v1");
        scenario.clock().advance(Duration.ofMinutes(1));
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
    }

    @Test
    void keepsAWorkingVersionWhenANewerOneIsRejectedAndThePreviousCannotBeRead() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(true, scenario.serviceBuilder());
        scenario.rotate();
        scenario.clock().advance(INTERVAL.minus(MILLISECOND));

        assertThatThrownBy(() -> executor.run(secret -> {
            scenario.store().failNext(Scenario.SECRET, new IllegalStateException("throttled"));
            throw new Scenario.Rejected(secret.getSecret());
        })).isInstanceOf(Scenario.Rejected.class).hasMessage("v2");

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
    }

    @Test
    void dropsTheHeldVersionWhenItIsRejectedAfterANewerOne() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(true, scenario.serviceBuilder());
        scenario.rotate();
        scenario.clock().advance(INTERVAL.minus(MILLISECOND));

        assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1", "v2")))
                .isInstanceOf(Scenario.Rejected.class).hasMessage("v1");

        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
    }

    @Test
    void aRefreshByHandThatFindsTheSameVersionCountsFromItsOwnRead() throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        SecretExecutor<SimpleSecret> executor = holdingV1(false, scenario.serviceBuilder()
                .refreshAhead(false)
                .lifecycleListener(pausingAtTheSecondRead(read, goOn)));
        scenario.clock().advance(INTERVAL);
        Future<String> refreshing = threads.submit(() -> executor.run(Scenario.rejecting()));
        read.await();
        scenario.clock().advance(Duration.ofMinutes(1));

        executor.updateLatest();
        goOn.countDown();
        refreshing.get();

        scenario.clock().advance(INTERVAL.minus(MILLISECOND));
        executor.run(Scenario.rejecting());
        assertThat(scenario.currentFetches()).isEqualTo(3);
    }

    @Test
    void aRefreshByHandWinsOverANewerVersionBeingTried() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(true, scenario.serviceBuilder());
        scenario.rotate();
        scenario.clock().advance(INTERVAL);

        executor.run(secret -> {
            executor.updateLatest();
            return secret;
        });
        executor.run(Scenario.rejecting());

        assertThat(scenario.currentFetches()).isEqualTo(3);
    }

    @Test
    void aFailedRefreshSaysNothingAboutAVersionThatIsGone() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(true, scenario.serviceBuilder().store(store));
        scenario.clock().advance(Duration.ofHours(1));
        scenario.store().failNext(Scenario.SECRET, new IllegalStateException("throttled"));
        Future<String> refreshing = refreshSlowly(executor);

        executor.updateLatest();
        store.answer.countDown();

        assertThat(refreshing.get()).isEqualTo("v1");
        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v1");
    }

    @Test
    void aRefreshByHandWinsOverASlowOneByTime() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1(true, scenario.serviceBuilder().store(store));
        scenario.rotate();
        scenario.clock().advance(INTERVAL.minus(MILLISECOND));
        Future<String> refreshing = refreshSlowly(executor);

        executor.updateLatest();
        store.answer.countDown();

        assertThat(refreshing.get()).isEqualTo("v2");
        assertThat(scenario.currentFetches()).isEqualTo(3);
    }

    @Test
    void firstRunsThatFailTogetherShareOneRead() throws Exception {
        SecretExecutor<SimpleSecret> executor = build(false, scenario.serviceBuilder().store(store));
        store.failure = Optional.of(new IllegalStateException("down"));
        Future<String> first = refreshSlowly(executor);
        List<Future<String>> others = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            others.add(runUntilItWaits(executor));
        }

        store.answer.countDown();

        assertThatThrownBy(first::get).cause().isSameAs(store.failure.orElseThrow());
        for (Future<String> other : others) {
            assertThatThrownBy(other::get).hasCauseInstanceOf(SecretStoreException.class);
        }
        assertThat(store.calls).hasValue(1);
        store.failure = Optional.empty();
        scenario.rotate();
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
    }

    private SecretExecutor<SimpleSecret> holdingV1(boolean rotationAware, SecretServiceBuilder service) throws Exception {
        return holdingV1(build(rotationAware, service));
    }

    private SecretExecutor<SimpleSecret> holdingV1(SecretExecutor<SimpleSecret> executor) throws Exception {
        scenario.rotate();
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        scenario.takeLog();
        return executor;
    }

    private static SecretExecutor<SimpleSecret> build(boolean rotationAware, SecretServiceBuilder service) {
        return buildAsConfigured(rotationAware, service.refreshInterval(INTERVAL));
    }

    private static SecretExecutor<SimpleSecret> buildAsConfigured(boolean rotationAware, SecretServiceBuilder service) {
        SecretExecutorBuilder<SimpleSecret> builder = service.build()
                .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class);
        return (rotationAware ? builder.withAutoUpdateOn(Scenario.Rejected.class) : builder).build();
    }

    private String runWithAFailingStore(SecretExecutor<SimpleSecret> executor) throws Exception {
        scenario.store().failNext(Scenario.SECRET, new IllegalStateException("throttled"));
        return executor.run(Scenario.rejecting());
    }

    /** Starts a run whose read doesn't end until the test counts down {@link SlowStore#answer}. */
    private Future<String> refreshSlowly(SecretExecutor<SimpleSecret> executor) throws Exception {
        store.slow = true;
        Future<String> run = threads.submit(() -> executor.run(Scenario.rejecting()));
        store.asked.await();
        return run;
    }

    /** Starts a run that can't go on until the store answers another one. */
    private Future<String> runUntilItWaits(SecretExecutor<SimpleSecret> executor) {
        AtomicReference<Thread> running = new AtomicReference<>(Thread.currentThread());
        Future<String> run = threads.submit(() -> {
            running.set(Thread.currentThread());
            return executor.run(Scenario.rejecting());
        });
        while (running.get().getState() != Thread.State.WAITING) {
            assertThat(run).isNotDone();
            Thread.onSpinWait();
        }
        return run;
    }

    private static SecretLifecycleListener pausingAtTheSecondRead(CountDownLatch read, CountDownLatch goOn) {
        AtomicInteger reads = new AtomicInteger();
        return new SecretLifecycleListener() {
            @Override
            public void onLatestRetrieved(String secretName) {
                if (reads.incrementAndGet() == 2) {
                    read.countDown();
                    awaitQuietly(goOn);
                }
            }
        };
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private final class SlowStore implements SecretStore {

        private final CountDownLatch asked = new CountDownLatch(1);
        private final CountDownLatch answer = new CountDownLatch(1);
        private final AtomicInteger calls = new AtomicInteger();
        private volatile boolean slow;
        private volatile Optional<RuntimeException> failure = Optional.empty();

        @Override
        public Optional<StoredSecret> getCurrent(String secretName) {
            calls.incrementAndGet();
            if (slow) {
                asked.countDown();
                awaitQuietly(answer);
            }
            if (failure.isPresent()) {
                throw failure.get();
            }
            return scenario.store().getCurrent(secretName);
        }

        @Override
        public Optional<StoredSecret> getPrevious(String secretName) {
            return scenario.store().getPrevious(secretName);
        }
    }
}
