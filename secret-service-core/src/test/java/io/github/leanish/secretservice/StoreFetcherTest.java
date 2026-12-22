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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.leanish.secretservice.StoreFetcher.Answer;
import io.github.leanish.secretservice.StoreFetcher.Stage;

@Timeout(30)
class StoreFetcherTest {

    private final TestClock clock = new TestClock();
    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch called = new CountDownLatch(1);
    private final CountDownLatch answer = new CountDownLatch(1);
    private final ExecutorService threads = Executors.newCachedThreadPool();

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    /** A store whose answers wait for the test. */
    private SecretStore store(Runnable outcome) {
        return new SecretStore() {
            @Override
            public Optional<StoredSecret> getCurrent(String secretName) {
                int call = calls.incrementAndGet();
                called.countDown();
                await(answer);
                outcome.run();
                return Optional.of(new StoredSecret("answer " + call, Instant.EPOCH));
            }

            @Override
            public Optional<StoredSecret> getPrevious(String secretName) {
                return Optional.empty();
            }
        };
    }

    @Test
    void sharesACallBetweenFetchesAtTheSameTime() throws Exception {
        StoreFetcher fetcher = new StoreFetcher(store(() -> { }), Duration.ZERO, clock);
        List<Future<Answer>> fetches = fetchTogether(fetcher);

        for (Future<Answer> fetch : fetches) {
            assertThat(fetch.get().secret().orElseThrow().payload()).isEqualTo("answer 1");
            assertThat(fetch.get().fetchedAt()).isEqualTo(clock.instant());
        }
        assertThat(calls).hasValue(1);
    }

    @Test
    void callsAgainForALaterFetchWhateverTheClockDoes() {
        answer.countDown();
        StoreFetcher fetcher = new StoreFetcher(store(() -> { }), Duration.ZERO, clock);

        fetcher.fetch("a", Stage.CURRENT);
        clock.advance(Duration.ofHours(-1));
        fetcher.fetch("a", Stage.CURRENT);

        assertThat(calls).hasValue(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 60})
    void callsAgainAfterTheClockFailed(int minRefetchSeconds) {
        answer.countDown();
        StoreFetcher fetcher = new StoreFetcher(store(() -> { }), Duration.ofSeconds(minRefetchSeconds), clock);
        clock.beforeNextReading(() -> {
            throw new IllegalStateException("the clock is broken");
        });
        assertThatThrownBy(() -> fetcher.fetch("a", Stage.CURRENT)).hasMessage("the clock is broken");
        clock.beforeNextReading(() -> {
            throw new StackOverflowError();
        });
        assertThatThrownBy(() -> fetcher.fetch("a", Stage.CURRENT)).isInstanceOf(StackOverflowError.class);

        assertThat(fetcher.fetch("a", Stage.CURRENT).secret()).isPresent();

        assertThat(calls).hasValue(3);
    }

    @Test
    void reportsTheStoresFailureWhenTheClockFailsToo() {
        answer.countDown();
        IllegalStateException failure = new IllegalStateException("access denied");
        StoreFetcher fetcher = new StoreFetcher(store(() -> {
            throw failure;
        }), Duration.ofMinutes(1), clock);

        for (int i = 0; i < 2; i++) {
            clock.beforeNextReading(() -> {
                throw new IllegalStateException("the clock is broken");
            });
            assertThatThrownBy(() -> fetcher.fetch("a", Stage.CURRENT)).isSameAs(failure);
        }
        assertThat(calls).hasValue(2);
    }

    @Test
    void callsAgainAfterAnErrorOfTheStore() {
        answer.countDown();
        StoreFetcher fetcher = new StoreFetcher(store(() -> {
            throw new StackOverflowError();
        }), Duration.ofMinutes(1), clock);

        assertThatThrownBy(() -> fetcher.fetch("a", Stage.CURRENT)).isInstanceOf(StackOverflowError.class);
        assertThatThrownBy(() -> fetcher.fetch("a", Stage.CURRENT)).isInstanceOf(StackOverflowError.class);
        assertThat(calls).hasValue(2);
    }

    @Test
    void keepsSecretsAndVersionsApart() {
        answer.countDown();
        StoreFetcher fetcher = new StoreFetcher(store(() -> { }), Duration.ofMinutes(1), clock);

        fetcher.fetch("a", Stage.CURRENT);
        fetcher.fetch("b", Stage.CURRENT);

        assertThat(calls).hasValue(2);
        assertThat(fetcher.fetch("a", Stage.PREVIOUS).secret()).isEmpty();
    }

    /** A future treats these two as its own when it fails with them. */
    @ParameterizedTest
    @ValueSource(classes = {CancellationException.class, CompletionException.class, IllegalStateException.class})
    void givesTheOthersNewExceptionsWhateverTheStoreThrows(Class<? extends RuntimeException> type) throws Exception {
        RuntimeException original = Map.<Class<?>, RuntimeException>of(
                CancellationException.class, new CancellationException("s3cr3t"),
                CompletionException.class, new CompletionException("s3cr3t", new IllegalArgumentException("s3cr3t")),
                IllegalStateException.class, new IllegalStateException("s3cr3t")).get(type);
        StoreFetcher fetcher = new StoreFetcher(store(() -> {
            throw original;
        }), Duration.ZERO, clock);

        List<Throwable> failures = new ArrayList<>();
        for (Future<Answer> fetch : fetchTogether(fetcher)) {
            failures.add(catchThrowable(fetch::get).getCause());
        }

        assertThat(failures.getFirst()).isSameAs(original);
        assertThat(failures.subList(1, failures.size())).doesNotHaveDuplicates().allSatisfy(failure -> assertThat(failure)
                .isInstanceOf(SecretStoreException.class)
                .cause().isInstanceOf(RedactedException.class).hasMessage(type.getName()).hasNoCause());
    }

    @Test
    void releasesTheOthersWhenTheStoreEndsInAnError() throws Exception {
        StoreFetcher fetcher = new StoreFetcher(store(() -> {
            throw new StackOverflowError();
        }), Duration.ZERO, clock);
        List<Future<Answer>> fetches = fetchTogether(fetcher);

        assertThatThrownBy(fetches.getFirst()::get).hasCauseInstanceOf(StackOverflowError.class);
        for (Future<Answer> fetch : fetches.subList(1, fetches.size())) {
            assertThatThrownBy(fetch::get).cause().isInstanceOf(SecretStoreException.class).hasNoCause();
        }
        assertThatThrownBy(() -> fetcher.fetch("a", Stage.CURRENT)).isInstanceOf(StackOverflowError.class);
        assertThat(calls).hasValue(2);
    }

    /** Starts one fetch and, while the store is busy with it, four more. Then lets the store answer. */
    private List<Future<Answer>> fetchTogether(StoreFetcher fetcher) {
        List<Future<Answer>> fetches = new ArrayList<>();
        fetches.add(threads.submit(() -> fetcher.fetch("a", Stage.CURRENT)));
        await(called);
        List<Thread> waiting = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            fetches.add(threads.submit(() -> {
                synchronized (waiting) {
                    waiting.add(Thread.currentThread());
                }
                return fetcher.fetch("a", Stage.CURRENT);
            }));
        }
        org.awaitility.Awaitility.await().until(() -> {
            synchronized (waiting) {
                return waiting.size() == 4
                        && waiting.stream().allMatch(thread -> thread.getState() == Thread.State.WAITING);
            }
        });
        answer.countDown();
        return fetches;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
