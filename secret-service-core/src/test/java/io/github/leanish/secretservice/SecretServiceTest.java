/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.leanish.secretservice.Scenario.Rejected;
import io.github.leanish.secretservice.testkit.InMemorySecretStore;

class SecretServiceTest {

    private final Scenario scenario = new Scenario();

    @Test
    void leavesABuilderUnchangedWhenItConfiguresAnother() throws Exception {
        scenario.rotate();
        scenario.rotate();
        SecretExecutorBuilder<SimpleSecret> plain = scenario.serviceBuilder().build()
                .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class);
        SecretExecutorBuilder<SimpleSecret> recovering = plain.withAutoUpdateOn(Rejected.class);

        assertThat(recovering.build().run(Scenario.rejecting("v2"))).isEqualTo("v1");
        assertThatThrownBy(() -> plain.build().run(Scenario.rejecting("v2"))).isInstanceOf(Rejected.class);
    }

    @Test
    void readsOneSecretAsDifferentTypes() {
        scenario.rotate();
        SecretService service = scenario.serviceBuilder().minRefetchInterval(Duration.ofMinutes(1)).build();

        String simple = service.executorBuilderFor("a", SimpleSecret.class).build().run(SimpleSecret::getSecret);
        Map<String, String> map = service.executorBuilderFor("b").build().run(secret -> secret);

        assertThat(simple).isEqualTo("v1");
        assertThat(map).containsExactly(Map.entry("secret", "v1"));
        assertThat(scenario.currentFetches()).isEqualTo(1);
    }

    @Test
    void logsAFailureOfTheLifecycleListenerWithoutWhatItSays() {
        List<LogRecord> logged = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException(
                "message with s3cr3t", new IllegalArgumentException("cause with s3cr3t"));
        failure.addSuppressed(new IllegalArgumentException("suppressed with s3cr3t"));

        useWithAFailingLifecycleListener(failure, logged::add);

        assertThat(logged).singleElement().satisfies(entry -> {
            assertThat(entry.getLevel()).isEqualTo(Level.WARNING);
            StringWriter printed = new StringWriter();
            entry.getThrown().printStackTrace(new PrintWriter(printed));
            assertThat(entry.getMessage() + printed)
                    .contains(IllegalStateException.class.getName(), "at " + SecretServiceTest.class.getName())
                    .doesNotContain("s3cr3t");
        });
    }

    @Test
    void carriesOnWhenLoggingFailsToo() {
        List<LogRecord> logged = new ArrayList<>();

        String used = useWithAFailingLifecycleListener(new IllegalStateException("broken"), entry -> {
            logged.add(entry);
            throw new IllegalStateException("the disk is full");
        });

        assertThat(used).isEqualTo("v1");
        assertThat(logged).hasSize(1);
    }

    /** Runs an action while the listener throws this exception once and the log goes to the given consumer. */
    private String useWithAFailingLifecycleListener(RuntimeException failure, Consumer<LogRecord> log) {
        try (LifecycleLog ignored = new LifecycleLog(log)) {
            scenario.rotate();
            return scenario.serviceBuilder().lifecycleListener(new SecretLifecycleListener() {
                @Override
                public void onLatestRetrieved(String secretName) {
                    throw failure;
                }
            }).build().executorBuilderFor("any", SimpleSecret.class).build().run(SimpleSecret::getSecret);
        }
    }

    @Test
    void carriesOnWhenTheLifecycleListenerFails() throws Exception {
        scenario.rotate();
        scenario.rotate();
        SecretExecutor<SimpleSecret> executor = scenario.serviceBuilder()
                .lifecycleListener(new CountingLifecycleListener((name, tags) -> {
                    throw new IllegalSecretException("the metrics library is broken");
                }))
                .build()
                .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                .withAutoUpdateOn(IllegalSecretException.class)
                .build();
        List<String> used = new ArrayList<>();

        executor.run(secret -> used.add(secret.getSecret()));
        executor.run(secret -> used.add(secret.getSecret()));

        assertThat(used).containsExactly("v2", "v2");
        assertThat(scenario.currentFetches()).isEqualTo(1);
    }

    @Nested
    class Configuring {

        @Test
        void needsAPropertySource() {
            SecretServiceBuilder builder = SecretService.builder();

            assertThatIllegalStateException().isThrownBy(builder::build);
        }

        @Test
        void needsAStoreAndAPrefixTogether() {
            SecretServiceBuilder onlyStore = SecretService.builder().propertySource(name -> null)
                    .store(scenario.store());
            SecretServiceBuilder onlyPrefix = SecretService.builder().propertySource(name -> null)
                    .externalReferencePrefix("stored:");

            assertThatIllegalStateException().isThrownBy(onlyStore::build);
            assertThatIllegalStateException().isThrownBy(onlyPrefix::build);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "{", "{x", " stored:", "\tstored:", "\u2003stored:"})
        void refusesAPrefixThatAnInlineValueCouldStartWith(String prefix) {
            SecretServiceBuilder builder = scenario.serviceBuilder().externalReferencePrefix(prefix);

            assertThatIllegalStateException().isThrownBy(builder::build);
        }

        @Test
        void refusesIntervalsThatMakeNoSense() {
            SecretServiceBuilder zeroRefresh = scenario.serviceBuilder().refreshInterval(Duration.ZERO);
            SecretServiceBuilder negativeRefetch = scenario.serviceBuilder()
                    .minRefetchInterval(Duration.ofMillis(-1));
            SecretServiceBuilder negativeMaxAge = scenario.serviceBuilder().maxAgeIfError(Duration.ofMillis(-1));
            SecretExecutorBuilder<SimpleSecret> executor = scenario.serviceBuilder().build()
                    .executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class);

            assertThatIllegalArgumentException().isThrownBy(zeroRefresh::build);
            assertThatIllegalArgumentException().isThrownBy(negativeMaxAge::build);
            assertThatIllegalArgumentException().isThrownBy(negativeRefetch::build);
            assertThatIllegalArgumentException().isThrownBy(() -> executor.withRefreshInterval(Duration.ZERO));
        }

        @Test
        void refreshesByTimeWithTheDefaultSettings() {
            InMemorySecretStore store = new InMemorySecretStore();
            store.put("key", "{\"secret\": \"v1\"}");
            TestClock clock = new TestClock();
            SecretExecutor<SimpleSecret> executor = SecretService.builder()
                    .propertySource(name -> "stored:key")
                    .store(store)
                    .externalReferencePrefix("stored:")
                    .refreshInterval(Duration.ofMinutes(10))
                    .clock(clock)
                    .build()
                    .executorBuilderFor("any", SimpleSecret.class)
                    .build();
            executor.run(secret -> secret);

            clock.advance(Duration.ofMinutes(9).minusMillis(1));
            executor.run(secret -> secret);
            assertThat(store.currentFetches("key")).isEqualTo(1);
            clock.advance(Duration.ofMinutes(1).plusMillis(1));
            executor.run(secret -> secret);
            assertThat(store.currentFetches("key")).isEqualTo(2);
        }

        @Test
        void worksWithInlineValuesOnly() {
            SecretService service = SecretService.builder().propertySource(name -> "{\"key\": \"value\"}").build();

            String value = service.executorBuilderFor("any").build().run(secret -> secret.get("key"));

            assertThat(value).isEqualTo("value");
            assertThat(service.updateLatest("any")).isZero();
        }

        @Test
        void rejectsNullsAtTheCall() {
            SecretService service = scenario.serviceBuilder().build();
            SecretExecutorBuilder<SimpleSecret> builder = service.executorBuilderFor("any", SimpleSecret.class);

            assertThatNullPointerException().isThrownBy(() -> service.executorBuilderFor(null));
            assertThatNullPointerException().isThrownBy(() -> service.executorBuilderFor("any", null));
            assertThatNullPointerException().isThrownBy(() -> service.updateLatest(null));
            assertThatNullPointerException().isThrownBy(() -> builder.withAutoUpdateOn(null));
            assertThatNullPointerException().isThrownBy(() -> builder.withUpdateListener(null));
            assertThatNullPointerException().isThrownBy(() -> builder.withRefreshInterval(null));
        }
    }

    @Nested
    class ResolvingAProperty {

        private final List<String> lookups = new ArrayList<>();

        @Test
        void failsWithoutAValue() {
            SecretExecutorBuilder<SimpleSecret> builder = builderFor(null);
            assertThat(lookups).isEmpty();

            assertThatIllegalStateException().isThrownBy(builder::build).withMessageContaining(Scenario.PROPERTY);

            assertThat(lookups).containsExactly(Scenario.PROPERTY);
            assertThat(scenario.currentFetches()).isZero();
            assertThat(scenario.takeLog()).isEmpty();
        }

        @Test
        void failsWithAReferenceWithoutAName() {
            SecretExecutorBuilder<SimpleSecret> builder = builderFor(Scenario.PREFIX);

            assertThatIllegalArgumentException().isThrownBy(builder::build)
                    .withMessageContaining(Scenario.PROPERTY)
                    .withMessageNotContaining(Scenario.PREFIX);
        }

        @Test
        void failsWithAMalformedInlineValue() {
            SecretExecutorBuilder<SimpleSecret> builder = builderFor("s3cr3t-that-is-not-JSON");

            assertThatThrownBy(builder::build)
                    .isInstanceOf(InvalidSecretFormatException.class)
                    .hasMessageContaining(Scenario.PROPERTY)
                    .hasMessageNotContaining("s3cr3t");
        }

        @Test
        void callsTheStoreOnlyWhenTheExecutorIsUsed() {
            SecretExecutor<SimpleSecret> executor = builderFor(Scenario.PREFIX + Scenario.SECRET).build();
            assertThat(scenario.currentFetches()).isZero();

            assertThatThrownBy(executor::updateLatest).isInstanceOf(UnknownSecretException.class);
            assertThat(scenario.currentFetches()).isEqualTo(1);
        }

        private SecretExecutorBuilder<SimpleSecret> builderFor(String value) {
            return scenario.serviceBuilder().propertySource(name -> {
                lookups.add(name);
                return value;
            }).build().executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class);
        }
    }

    @Nested
    class RefreshingByName {

        private final SecretService service = scenario.serviceBuilder().build();

        @Test
        void refreshesEveryExecutorOfTheSecretInOrder() {
            scenario.rotate();
            List<String> notified = new ArrayList<>();
            SecretExecutor<SimpleSecret> first = executor(secret -> notified.add("first " + secret.getSecret()));

            assertThat(service.updateLatest(Scenario.SECRET)).isEqualTo(1);
            assertThat(notified).containsExactly("first v1");

            SecretExecutor<SimpleSecret> second = executor(secret -> notified.add("second " + secret.getSecret()));
            scenario.rotate();
            assertThat(service.updateLatest(Scenario.SECRET)).isEqualTo(2);

            assertThat(notified).containsExactly("first v1", "first v2", "second v2");
            assertThat(List.of(first, second)).allSatisfy(executor -> assertThat(
                    executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("v2"));
        }

        @Test
        void refreshesAnExecutorBuiltDuringARefreshTheNextTime() {
            scenario.rotate();
            List<SecretExecutor<SimpleSecret>> builtMeanwhile = new ArrayList<>();
            SecretExecutor<SimpleSecret> executor = executor(secret -> builtMeanwhile.add(executor(other -> { })));

            assertThat(service.updateLatest(Scenario.SECRET)).isEqualTo(1);

            assertThat(builtMeanwhile).hasSize(1);
            assertThat(service.updateLatest(Scenario.SECRET)).isEqualTo(2);
            assertThat(executor).isNotNull();
        }

        @Test
        void refreshesNothingForAnotherName() {
            SecretExecutor<SimpleSecret> executor = executor(secret -> { });

            assertThat(service.updateLatest(Scenario.PROPERTY)).isZero();

            assertThat(scenario.currentFetches()).isZero();
            assertThat(executor).isNotNull();
        }

        @Test
        void triesAllOfThemWhenSomeFail() {
            scenario.store().put(Scenario.SECRET, "{\"JWT_SECRET\": \"only a token key\"}");
            List<JwtSecret> notified = new ArrayList<>();
            SecretExecutor<SimpleSecret> failing = executor(secret -> { });
            SecretExecutor<JwtSecret> working = service.executorBuilderFor("other", JwtSecret.class)
                    .withUpdateListener(notified::add)
                    .build();
            SecretExecutor<SimpleSecret> failingToo = executor(secret -> { });

            assertThatThrownBy(() -> service.updateLatest(Scenario.SECRET))
                    .isInstanceOf(SecretRefreshException.class)
                    .hasMessageContaining(Scenario.SECRET)
                    .hasCauseInstanceOf(InvalidSecretFormatException.class)
                    .satisfies(thrown -> assertThat(thrown.getSuppressed()).singleElement()
                            .isInstanceOf(InvalidSecretFormatException.class));

            assertThat(notified).hasSize(1);
            assertThat(List.of(failing, working, failingToo)).hasSize(3);
        }

        @Test
        void forgetsExecutorsNobodyUses() {
            WeakReference<SecretExecutor<SimpleSecret>> unused = new WeakReference<>(executor(secret -> { }));
            await().until(() -> {
                System.gc();
                return unused.refersTo(null);
            });

            assertThat(service.updateLatest(Scenario.SECRET)).isZero();

            scenario.rotate();
            SecretExecutor<SimpleSecret> used = executor(secret -> { });
            assertThat(service.updateLatest(Scenario.SECRET)).isEqualTo(1);
            assertThat(used).isNotNull();
        }

        private SecretExecutor<SimpleSecret> executor(SecretUpdateListener<SimpleSecret> listener) {
            return service.executorBuilderFor(Scenario.PROPERTY, SimpleSecret.class)
                    .withUpdateListener(listener)
                    .build();
        }
    }
}
