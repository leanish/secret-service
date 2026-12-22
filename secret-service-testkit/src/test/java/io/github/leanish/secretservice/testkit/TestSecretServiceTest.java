/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.github.leanish.secretservice.JwtSecret;
import io.github.leanish.secretservice.SecretExecutor;
import io.github.leanish.secretservice.SecretExecutorBuilder;
import io.github.leanish.secretservice.SecretService;
import io.github.leanish.secretservice.SimpleSecret;

class TestSecretServiceTest {

    private static final SimpleSecret SECRET = new SimpleSecret("known");

    @Test
    void givesOneValueToEveryProperty() {
        SecretService service = TestSecretService.ofValue(SECRET);

        for (String property : List.of("orders", "billing")) {
            SimpleSecret used = service.executorBuilderFor(property, SimpleSecret.class).build().run(secret -> secret);
            assertThat(used).isSameAs(SECRET);
        }
        assertThat(service.updateLatest("orders")).isZero();
    }

    @Test
    void givesEachPropertyItsOwnValue() {
        SecretService service = TestSecretService.ofProperties(
                Map.of("orders", SECRET, "database", Map.of("host", "localhost")));

        SimpleSecret simple = service.executorBuilderFor("orders", SimpleSecret.class).build().run(secret -> secret);
        String host = service.executorBuilderFor("database").build().run(secret -> secret.get("host"));

        assertThat(simple).isSameAs(SECRET);
        assertThat(host).isEqualTo("localhost");
        assertThatIllegalStateException()
                .isThrownBy(() -> service.executorBuilderFor("billing", SimpleSecret.class).build())
                .withMessageContaining("billing");
    }

    @Test
    void refusesAnotherTypeWithoutShowingTheValue() {
        SecretService service = TestSecretService.ofValue(SECRET);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.executorBuilderFor("orders", JwtSecret.class).build())
                .withMessageContaining("orders").withMessageNotContaining("known");
        assertThatIllegalArgumentException().isThrownBy(() -> service.executorBuilderFor("orders").build());
    }

    @Test
    void refusesAMapOfAnythingButStrings() {
        for (Map<?, ?> map : List.of(Map.of("port", 5432), Map.of(5432, "port"))) {
            SecretService service = TestSecretService.ofValue(map);

            assertThatIllegalArgumentException().isThrownBy(() -> service.executorBuilderFor("database").build())
                    .withMessageContaining("map of strings").withMessageNotContaining("5432");
            assertThat(service.executorBuilderFor("database", Map.class).build()).isNotNull();
        }
    }

    @Test
    void neverRetriesNorRefreshes() {
        SecretExecutorBuilder<SimpleSecret> builder = TestSecretService.ofValue(SECRET)
                .executorBuilderFor("orders", SimpleSecret.class)
                .withAutoUpdateOn(IllegalStateException.class)
                .withRefreshInterval(Duration.ofMinutes(1));
        List<SimpleSecret> used = new ArrayList<>();

        assertThatThrownBy(() -> builder.build().run(secret -> {
            used.add(secret);
            throw new IllegalStateException("rejected");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(used).hasSize(1);
        assertThatIllegalArgumentException().isThrownBy(() -> builder.withRefreshInterval(Duration.ZERO));
    }

    @Test
    void notifiesEachExecutorsListenerOnce() {
        List<SimpleSecret> notified = new ArrayList<>();
        SecretExecutorBuilder<SimpleSecret> builder = TestSecretService.ofValue(SECRET)
                .executorBuilderFor("orders", SimpleSecret.class)
                .withUpdateListener(notified::add);
        SecretExecutor<SimpleSecret> first = builder.build();
        SecretExecutor<SimpleSecret> second = builder.build();

        assertThat(first.<Integer, RuntimeException>run(secret -> notified.size())).isEqualTo(1);
        first.updateLatest();
        assertThat(notified).hasSize(1);
        second.updateLatest();
        assertThat(notified).hasSize(2);
    }

    @Test
    void refusesToBeUsedByItsOwnUpdateListener() {
        AtomicReference<SecretExecutor<SimpleSecret>> self = new AtomicReference<>();
        List<Throwable> failures = new ArrayList<>();
        self.set(TestSecretService.ofValue(SECRET).executorBuilderFor("orders", SimpleSecret.class)
                .withUpdateListener(secret -> failures.add(catchThrowable(() -> self.get().run(used -> used))))
                .build());

        self.get().updateLatest();

        assertThat(failures).singleElement().isInstanceOf(IllegalStateException.class);
        assertThat(self.get().<SimpleSecret, RuntimeException>run(used -> used)).isSameAs(SECRET);
    }

    @Test
    void letsAListenersFailureReachTheTest() {
        SecretExecutor<SimpleSecret> executor = TestSecretService.ofValue(SECRET)
                .executorBuilderFor("orders", SimpleSecret.class)
                .withUpdateListener(secret -> {
                    throw new IllegalStateException("could not install");
                })
                .build();

        assertThatThrownBy(executor::updateLatest).hasMessage("could not install");
    }
}
