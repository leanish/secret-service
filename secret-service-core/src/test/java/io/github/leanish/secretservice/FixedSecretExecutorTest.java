/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.github.leanish.secretservice.Scenario.Rejected;
import io.github.leanish.secretservice.testkit.RecordingLifecycleListener;
import io.github.leanish.secretservice.testkit.RecordingLifecycleListener.EventType;

@Timeout(30)
class FixedSecretExecutorTest {

    private static final String PROPERTY = "orders.api-key";
    private static final String INLINE = "{\"secret\": \"inline-value\"}";

    private final Scenario scenario = new Scenario();
    private final List<SimpleSecret> notified = new ArrayList<>();

    @Test
    void runsWithTheInlineValueAndNotifiesItOnce() throws Exception {
        SecretExecutor<SimpleSecret> executor = inline(notified::add);

        assertThat(executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("inline-value");
        executor.run(secret -> secret);
        executor.updateLatest();

        assertThat(notified).containsExactly(new SimpleSecret("inline-value"));
        assertThat(scenario.takeLog()).isEmpty();
        assertThat(scenario.currentFetches()).isZero();
    }

    @Test
    void notifiesBeforeTheFirstAction() {
        SecretExecutor<SimpleSecret> executor = inline(notified::add);

        assertThat(executor.<Integer, RuntimeException>run(secret -> notified.size())).isEqualTo(1);
    }

    @Test
    void notifiesOnARefreshThatComesFirst() {
        SecretExecutor<SimpleSecret> executor = inline(notified::add);

        executor.updateLatest();
        assertThat(notified).hasSize(1);

        executor.run(secret -> secret);
        assertThat(notified).hasSize(1);
    }

    @Test
    void holdsOtherRunsUntilTheListenerIsDone() throws Exception {
        CountDownLatch notifying = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        SecretExecutor<SimpleSecret> executor = inline(secret -> {
            notifying.countDown();
            await(finish);
            notified.add(secret);
        });
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            Future<Integer> first = threads.submit(() -> executor.run(secret -> notified.size()));
            await(notifying);
            Future<Integer> second = threads.submit(() -> executor.run(secret -> notified.size()));
            finish.countDown();

            assertThat(first.get()).isEqualTo(1);
            assertThat(second.get()).isEqualTo(1);
        }
    }

    @Test
    void neverRetriesTheAction() {
        SecretExecutor<SimpleSecret> executor = scenario.serviceBuilder().propertySource(name -> INLINE).build()
                .executorBuilderFor(PROPERTY, SimpleSecret.class)
                .withAutoUpdateOn(Rejected.class)
                .build();
        List<SimpleSecret> used = new ArrayList<>();

        assertThatThrownBy(() -> executor.run(secret -> {
            used.add(secret);
            throw new Rejected("rejected");
        })).isInstanceOf(Rejected.class);

        assertThat(used).hasSize(1);
    }

    @Test
    void reportsAFailingListenerOnceUnderThePropertyAndWithoutTheSecret() {
        RecordingLifecycleListener events = new RecordingLifecycleListener();
        SecretExecutor<SimpleSecret> executor = scenario.serviceBuilder()
                .propertySource(name -> INLINE)
                .lifecycleListener(events)
                .build()
                .executorBuilderFor(PROPERTY, SimpleSecret.class)
                .withUpdateListener(secret -> {
                    IllegalStateException failure = new IllegalStateException(
                            "rejected " + secret.getSecret(), new IllegalArgumentException(secret.getSecret()));
                    failure.addSuppressed(new IllegalArgumentException(secret.getSecret()));
                    throw failure;
                })
                .build();

        assertThat(executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("inline-value");
        executor.run(secret -> secret);

        assertThat(events.events()).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo(EventType.UPDATE_LISTENER_FAILURE);
            assertThat(event.name()).isEqualTo(PROPERTY);
            StringWriter printed = new StringWriter();
            event.failure().orElseThrow().printStackTrace(new PrintWriter(printed));
            assertThat(printed.toString())
                    .contains(IllegalStateException.class.getName(), "FixedSecretExecutorTest")
                    .doesNotContain("inline-value");
        });
    }

    @Test
    void refusesToBeUsedByItsOwnUpdateListener() {
        AtomicReference<SecretExecutor<SimpleSecret>> self = new AtomicReference<>();
        List<Throwable> failures = new ArrayList<>();
        self.set(inline(secret -> {
            failures.add(catchThrowable(() -> self.get().run(used -> used)));
            failures.add(catchThrowable(() -> self.get().updateLatest()));
        }));

        self.get().run(secret -> secret);

        assertThat(failures).hasSize(2).hasOnlyElementsOfType(IllegalStateException.class);
    }

    @Test
    void canBeMadeWithoutAService() {
        SecretExecutor<Integer> number = SecretExecutors.fixed(7);
        number.updateLatest();

        assertThat(number.<Integer, RuntimeException>run(value -> value + 1)).isEqualTo(8);
        assertThat(SecretExecutors.fixedSimple("known").<String, RuntimeException>run(SimpleSecret::getSecret))
                .isEqualTo("known");
        assertThatNullPointerException().isThrownBy(() -> SecretExecutors.fixed(null));
        assertThatNullPointerException().isThrownBy(() -> number.run(null));
    }

    private SecretExecutor<SimpleSecret> inline(SecretUpdateListener<SimpleSecret> listener) {
        return scenario.serviceBuilder().propertySource(name -> INLINE).build()
                .executorBuilderFor(PROPERTY, SimpleSecret.class)
                .withUpdateListener(listener)
                .build();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
