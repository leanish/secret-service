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

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

import io.github.leanish.secretservice.Scenario.Rejected;

class RotationAwareSecretExecutorTest {

    private final Scenario scenario = new Scenario();

    @Test
    void recoversFromASubclassOfTheTrigger() throws Exception {
        SecretExecutor<SimpleSecret> executor = holdingV1();
        scenario.rotate();

        String used = executor.run(secret -> {
            if (secret.getSecret().equals("v1")) {
                throw new Rejected("v1") {
                    private static final long serialVersionUID = 1L;
                };
            }
            return secret.getSecret();
        });

        assertThat(used).isEqualTo("v2");
    }

    @Test
    void returnsTheResultWhenTheUpdateListenerFails() throws Exception {
        scenario.rotate();
        List<String> used = new ArrayList<>();
        SecretExecutor<SimpleSecret> executor = scenario.serviceBuilder().build()
                .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                .withAutoUpdateOn(IllegalSecretException.class)
                .withUpdateListener(secret -> {
                    throw new IllegalSecretException("could not install " + secret.getSecret());
                })
                .build();

        assertThat(executor.<Boolean, RuntimeException>run(secret -> used.add(secret.getSecret()))).isTrue();

        assertThat(used).containsExactly("v1");
        assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v1",
                "updateListenerFailure " + Scenario.SECRET + " " + IllegalSecretException.class.getName());
        executor.run(secret -> secret);
        assertThat(scenario.takeLog()).containsExactly("cachedSuccess v1");
    }

    @Test
    void refusesToBeUsedByItsOwnUpdateListener() throws Exception {
        scenario.rotate();
        AtomicReference<SecretExecutor<SimpleSecret>> self = new AtomicReference<>();
        List<Throwable> failures = new ArrayList<>();
        self.set(scenario.serviceBuilder().build().executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                .withAutoUpdateOn(Rejected.class)
                .withUpdateListener(secret -> {
                    failures.add(catchThrowable(() -> self.get().run(Scenario.rejecting())));
                    failures.add(catchThrowable(() -> self.get().updateLatest()));
                })
                .build());

        assertThat(self.get().run(Scenario.rejecting())).isEqualTo("v1");

        assertThat(failures).hasSize(2).hasOnlyElementsOfType(IllegalStateException.class);
    }

    /** Without the refusal, the run inside the listener would wait for the read that is calling the listener. */
    @Test
    @Timeout(value = 30, threadMode = ThreadMode.SEPARATE_THREAD)
    void refusesToBeUsedByALifecycleListenerItIsReportingTo() throws Exception {
        AtomicReference<SecretExecutor<SimpleSecret>> self = new AtomicReference<>();
        List<Throwable> failures = new ArrayList<>();
        SecretLifecycleListener listener = new SecretLifecycleListener() {
            @Override
            public void onLatestRetrieved(String secretName) {
                failures.add(catchThrowable(() -> self.get().run(Scenario.rejecting("v1"))));
            }

            @Override
            public void onCachedFailure(SecretVersionInfo version) {
                failures.add(catchThrowable(() -> self.get().updateLatest()));
            }
        };
        self.set(scenario.serviceBuilder().lifecycleListener(listener).build()
                .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                .withAutoUpdateOn(Rejected.class)
                .build());
        scenario.rotate();
        self.get().run(Scenario.rejecting());
        scenario.rotate();

        assertThat(self.get().run(Scenario.rejecting("v1"))).isEqualTo("v2");

        assertThat(failures).hasSize(3).hasOnlyElementsOfType(IllegalStateException.class);
    }

    @Test
    @Timeout(value = 30, threadMode = ThreadMode.SEPARATE_THREAD)
    void refusesToBeUsedByALogHandlerToldOfAListenersFailure() throws Exception {
        AtomicReference<SecretExecutor<SimpleSecret>> self = new AtomicReference<>();
        List<Throwable> failures = new ArrayList<>();
        SecretLifecycleListener listener = new SecretLifecycleListener() {
            @Override
            public void onLatestRetrieved(String secretName) {
                throw new IllegalStateException("broken");
            }
        };
        self.set(scenario.serviceBuilder().lifecycleListener(listener).build()
                .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                .withAutoUpdateOn(Rejected.class)
                .build());
        scenario.rotate();

        try (LifecycleLog ignored = new LifecycleLog(
                entry -> failures.add(catchThrowable(() -> self.get().run(Scenario.rejecting("v1")))))) {
            self.get().run(Scenario.rejecting());
            scenario.rotate();

            assertThat(self.get().run(Scenario.rejecting("v1"))).isEqualTo("v2");
        }

        assertThat(failures).hasSize(2).hasOnlyElementsOfType(IllegalStateException.class);
    }

    @Test
    void rejectsANullAction() {
        assertThatNullPointerException().isThrownBy(() -> scenario.rotationAware().run(null));
    }

    private SecretExecutor<SimpleSecret> holdingV1() throws Rejected {
        scenario.rotate();
        SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
        assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
        scenario.takeLog();
        return executor;
    }

    @Nested
    class HoldingNothing {

        @Test
        void readsTheCurrentVersionOnceAndHoldsIt() throws Exception {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();

            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v1", "notify v1");

            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
            assertThat(scenario.takeLog()).containsExactly("cachedSuccess v1");
            assertThat(scenario.currentFetches()).isEqualTo(1);
        }

        @Test
        void fallsBackToThePreviousVersion() throws Exception {
            scenario.rotate();
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();

            assertThat(executor.run(Scenario.rejecting("v2"))).isEqualTo("v1");

            assertThat(scenario.takeLog()).containsExactly(
                    "latestRetrieved", "freshFailure v2", "previousRetrieved", "freshSuccess v1", "notify v1");
            assertThat(scenario.currentFetches()).isEqualTo(1);
            assertThat(scenario.previousFetches()).isEqualTo(1);
        }

        @Test
        void keepsUsingThePreviousVersionWhileItWorks() throws Exception {
            scenario.rotate();
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
            executor.run(Scenario.rejecting("v2"));
            scenario.takeLog();

            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");

            assertThat(scenario.takeLog()).containsExactly("cachedSuccess v1");
        }

        @Test
        void throwsTheSecondRejectionWithTheFirstSuppressed() {
            scenario.rotate();
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1", "v2")))
                    .isInstanceOf(Rejected.class)
                    .hasMessage("v1")
                    .satisfies(thrown -> assertThat(thrown.getSuppressed()).singleElement()
                            .satisfies(first -> assertThat(first).isInstanceOf(Rejected.class).hasMessage("v2")));

            assertThat(scenario.takeLog()).containsExactly(
                    "latestRetrieved", "freshFailure v2", "previousRetrieved", "freshFailure v1");
        }

        @Test
        void readsAgainAfterBothVersionsWereRejected() throws Exception {
            scenario.rotate();
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
            catchThrowable(() -> executor.run(Scenario.rejecting("v1", "v2")));

            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");

            assertThat(scenario.currentFetches()).isEqualTo(2);
        }

        @Test
        void throwsTheRejectionWhenThereIsNoPreviousVersion() {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1")))
                    .isInstanceOf(Rejected.class)
                    .hasNoSuppressedExceptions();

            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshFailure v1");
            assertThat(scenario.previousFetches()).isEqualTo(1);
        }

        @Test
        void neverRunsTheActionWithoutACurrentVersion() {
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
            List<SimpleSecret> used = new ArrayList<>();

            assertThatThrownBy(() -> executor.run(used::add))
                    .isInstanceOf(UnknownSecretException.class)
                    .hasMessageContaining(Scenario.SECRET);

            assertThat(used).isEmpty();
            assertThat(scenario.takeLog()).isEmpty();
        }

        @Test
        void countsNoFailureForAnotherException() {
            scenario.rotate();
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();

            assertThatThrownBy(() -> executor.run(secret -> {
                throw new IOException("timeout");
            })).isInstanceOf(IOException.class);

            assertThat(scenario.takeLog()).containsExactly("latestRetrieved");
            assertThat(scenario.previousFetches()).isZero();
        }

        @Test
        void throwsTheRejectionWhenThePreviousVersionCannotBeRead() {
            scenario.rotate();
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
            RuntimeException outage = new IllegalStateException("throttled");

            assertThatThrownBy(() -> executor.run(secret -> {
                scenario.store().failNext(Scenario.SECRET, outage);
                throw new Rejected(secret.getSecret());
            })).isInstanceOf(Rejected.class).hasSuppressedException(outage);

            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshFailure v2");
        }

        @Test
        void throwsTheRejectionWhenThePreviousVersionIsMalformed() {
            scenario.store().put(Scenario.SECRET, "not JSON");
            scenario.store().rotate(Scenario.SECRET, "{\"secret\": \"v2\"}");
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v2")))
                    .isInstanceOf(Rejected.class)
                    .satisfies(thrown -> assertThat(thrown.getSuppressed()).singleElement()
                            .isInstanceOf(InvalidSecretFormatException.class));

            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshFailure v2");
        }

        @Test
        void doesNotRetryAPreviousVersionThatIsTheRejectedOne() {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
            List<String> used = new ArrayList<>();

            assertThatThrownBy(() -> executor.run(secret -> {
                used.add(secret.getSecret());
                scenario.rotate();
                throw new Rejected(secret.getSecret());
            })).isInstanceOf(Rejected.class);

            assertThat(used).containsExactly("v1");
            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshFailure v1", "previousRetrieved");
        }
    }

    @Nested
    class HoldingAVersion {

        @Test
        void movesToTheCurrentVersionWhenTheHeldOneIsRejected() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();
            scenario.rotate();

            assertThat(executor.run(Scenario.rejecting("v1"))).isEqualTo("v2");

            assertThat(scenario.takeLog()).containsExactly(
                    "cachedFailure v1", "latestRetrieved", "freshSuccess v2", "notify v2");
            assertThat(scenario.currentFetches()).isEqualTo(2);
            assertThat(scenario.previousFetches()).isZero();
        }

        @Test
        void doesNotTryThePreviousVersionWhenTheCurrentOneIsNew() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();
            scenario.rotate();
            scenario.rotate();

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1", "v3"))).hasMessage("v3");

            assertThat(scenario.takeLog()).containsExactly("cachedFailure v1", "latestRetrieved", "freshFailure v3");
            assertThat(scenario.previousFetches()).isZero();
            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v3");
            assertThat(scenario.currentFetches()).isEqualTo(3);
        }

        @Test
        void fallsBackToThePreviousVersionWhenTheHeldOneIsStillCurrent() throws Exception {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = holdingV1AfterRotationsTo("v2");

            assertThat(executor.run(Scenario.rejecting("v2"))).isEqualTo("v1");

            assertThat(scenario.takeLog()).containsExactly(
                    "cachedFailure v2", "latestRetrieved", "previousRetrieved", "freshSuccess v1", "notify v1");
            assertThat(scenario.currentFetches()).isEqualTo(2);
            assertThat(scenario.previousFetches()).isEqualTo(1);
        }

        @Test
        void throwsTheSecondRejectionWhenThePreviousVersionFailsToo() throws Exception {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = holdingV1AfterRotationsTo("v2");

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1", "v2")))
                    .isInstanceOf(Rejected.class)
                    .hasMessage("v1");

            assertThat(scenario.takeLog()).containsExactly(
                    "cachedFailure v2", "latestRetrieved", "previousRetrieved", "freshFailure v1");
        }

        @Test
        void throwsTheRejectionAndDropsTheVersionWhenThereIsNoOther() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1"))).isInstanceOf(Rejected.class);

            assertThat(scenario.takeLog()).containsExactly("cachedFailure v1", "latestRetrieved");
            assertThat(scenario.previousFetches()).isEqualTo(1);
            executor.run(Scenario.rejecting());
            assertThat(scenario.currentFetches()).isEqualTo(3);
        }

        @Test
        void keepsTheVersionAfterAnotherException() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();

            assertThatThrownBy(() -> executor.run(secret -> {
                throw new IOException("timeout");
            })).isInstanceOf(IOException.class);

            assertThat(scenario.takeLog()).isEmpty();
            executor.run(Scenario.rejecting());
            assertThat(scenario.takeLog()).containsExactly("cachedSuccess v1");
        }

        @Test
        void countsNoFailureWhenTheSecondAttemptFailsForAnotherReason() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();
            scenario.rotate();

            assertThatThrownBy(() -> executor.run(secret -> {
                if (secret.getSecret().equals("v1")) {
                    throw new Rejected("v1");
                }
                throw new IOException("timeout");
            })).isInstanceOf(IOException.class).satisfies(
                    thrown -> assertThat(thrown.getSuppressed()).singleElement().isInstanceOf(Rejected.class));

            assertThat(scenario.takeLog()).containsExactly("cachedFailure v1", "latestRetrieved");
            executor.run(Scenario.rejecting());
            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2", "notify v2");
        }

        @Test
        void throwsTheRejectionWhenTheSecretIsGone() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();
            scenario.store().remove(Scenario.SECRET);

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v1")))
                    .isInstanceOf(Rejected.class)
                    .satisfies(thrown -> assertThat(thrown.getSuppressed()).singleElement()
                            .isInstanceOf(UnknownSecretException.class));

            assertThat(scenario.takeLog()).containsExactly("cachedFailure v1");
            assertThatThrownBy(() -> executor.run(Scenario.rejecting())).isInstanceOf(UnknownSecretException.class);
        }

        @Test
        void throwsTheRejectionWhenOnlyThePreviousVersionCannotBeRead() throws Exception {
            scenario.store().put(Scenario.SECRET, "not JSON");
            scenario.store().rotate(Scenario.SECRET, "{\"secret\": \"v2\"}");
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
            executor.run(Scenario.rejecting());
            scenario.takeLog();

            assertThatThrownBy(() -> executor.run(Scenario.rejecting("v2")))
                    .isInstanceOf(Rejected.class)
                    .satisfies(thrown -> assertThat(thrown.getSuppressed()).singleElement()
                            .isInstanceOf(InvalidSecretFormatException.class));

            assertThat(scenario.takeLog()).containsExactly("cachedFailure v2", "latestRetrieved");
            executor.run(Scenario.rejecting());
            assertThat(scenario.currentFetches()).isEqualTo(3);
        }

        @Test
        void throwsAnErrorWithoutRetrying() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();

            assertThatThrownBy(() -> executor.run(secret -> {
                throw new StackOverflowError();
            })).isInstanceOf(StackOverflowError.class);

            assertThat(scenario.takeLog()).isEmpty();
        }

        @Test
        void dropsTheVersionWhenTheSecondAttemptEndsInAnError() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();
            scenario.rotate();

            assertThatThrownBy(() -> executor.run(secret -> {
                if (secret.getSecret().equals("v1")) {
                    throw new Rejected("v1");
                }
                throw new StackOverflowError();
            })).isInstanceOf(StackOverflowError.class);

            scenario.takeLog();
            executor.run(Scenario.rejecting());
            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2", "notify v2");
        }

        @Test
        void throwsAnExceptionThatIsReusedByTheAction() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();
            scenario.rotate();
            Rejected reused = new Rejected("always the same");

            assertThatThrownBy(() -> executor.run(secret -> {
                throw reused;
            })).isSameAs(reused).hasNoSuppressedExceptions();
        }

        private SecretExecutor<SimpleSecret> holdingV1AfterRotationsTo(String version) throws Rejected {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor = scenario.rotationAware();
            assertThat(executor.run(Scenario.rejecting())).isEqualTo(version);
            scenario.takeLog();
            return executor;
        }
    }

    @Nested
    class Refreshing {

        @Test
        void onlyDropsTheVersion() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();
            scenario.rotate();

            executor.updateLatest();

            assertThat(scenario.takeLog()).isEmpty();
            assertThat(scenario.currentFetches()).isEqualTo(1);

            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2", "notify v2");
            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
            assertThat(scenario.takeLog()).containsExactly("cachedSuccess v2");
        }

        @Test
        void doesNotNotifyTheSameContentAgain() throws Exception {
            SecretExecutor<SimpleSecret> executor = holdingV1();

            executor.updateLatest();
            executor.run(Scenario.rejecting());

            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v1");
        }

        @Test
        void dropsTheVersionWhenARefreshByTimeFindsAnother() throws Exception {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor =
                    scenario.rotationAware(service -> service.refreshInterval(Duration.ofMinutes(5)).refreshAhead(false));
            executor.run(Scenario.rejecting());
            scenario.rotate();
            scenario.takeLog();

            scenario.clock().advance(Duration.ofMinutes(5).minusMillis(1));
            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");
            assertThat(scenario.takeLog()).containsExactly("cachedSuccess v1");

            scenario.clock().advance(Duration.ofMillis(1));
            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v2");
            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "freshSuccess v2", "notify v2");
        }

        @Test
        void keepsTheVersionWhenARefreshByTimeFindsTheSame() throws Exception {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor =
                    scenario.rotationAware(service -> service.refreshInterval(Duration.ofMinutes(5)));
            executor.run(Scenario.rejecting());
            scenario.takeLog();
            scenario.clock().advance(Duration.ofMinutes(5));

            assertThat(executor.run(Scenario.rejecting())).isEqualTo("v1");

            assertThat(scenario.takeLog()).containsExactly("latestRetrieved", "cachedSuccess v1");
        }

        @Test
        void goesBackToThePreviousVersionWhenTheRefreshedOneIsRejected() throws Exception {
            scenario.rotate();
            SecretExecutor<SimpleSecret> executor =
                    scenario.rotationAware(service -> service.refreshInterval(Duration.ofMinutes(5)));
            executor.run(Scenario.rejecting());
            scenario.rotate();
            scenario.takeLog();
            scenario.clock().advance(Duration.ofMinutes(5));

            assertThat(executor.run(Scenario.rejecting("v2"))).isEqualTo("v1");

            assertThat(scenario.takeLog()).containsExactly(
                    "latestRetrieved", "freshFailure v2", "previousRetrieved", "freshSuccess v1");
        }
    }
}
