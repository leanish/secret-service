/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CountingLifecycleListenerTest {

    private final List<String> counted = new ArrayList<>();

    private void count(String name, Map<String, String> tags) {
        counted.add(name + tags);
    }

    @Test
    void countsEachEventUnderTheSecretsName() {
        CountingLifecycleListener listener = new CountingLifecycleListener(this::count);
        SecretVersionInfo version = new SecretVersionInfo("key", Instant.EPOCH);
        RedactedException failure = RedactedException.of(new IllegalStateException());

        listener.onLatestRetrieved("key");
        listener.onPreviousRetrieved("key");
        listener.onFreshlyRetrievedSuccess(version);
        listener.onFreshlyRetrievedFailure(version);
        listener.onCachedSuccess(version);
        listener.onCachedFailure(version);
        listener.onUpdateListenerFailure("key", failure);
        listener.onTimedRefreshFailure("key", failure);
        listener.onStaleVersionDropped("key", failure);

        assertThat(counted).containsExactly(
                "latestRetrieved{secretName=key}", "previousRetrieved{secretName=key}",
                "freshlyRetrievedSuccess{secretName=key}", "freshlyRetrievedFailure{secretName=key}",
                "cachedSuccess{secretName=key}", "cachedFailure{secretName=key}",
                "updateListenerFailure{secretName=key}", "timedRefreshFailure{secretName=key}",
                "staleVersionDropped{secretName=key}");
    }

    @Test
    void sharesACounterBetweenNamesThatNormalizeToTheSame() {
        CountingLifecycleListener listener = new CountingLifecycleListener(
                this::count, CountingLifecycleListener.dropLeadingSegments(3, "_"));

        listener.onLatestRetrieved("a_b_c_key");
        listener.onLatestRetrieved("x_y_z_key");

        assertThat(counted).containsExactly("latestRetrieved{secretName=key}", "latestRetrieved{secretName=key}");
    }

    @ParameterizedTest
    @CsvSource({
            "3, _, a_b_c_name, name",
            "3, _, a_b_c_some_name, some_name",
            "3, _, a_b_c_, ''",
            "3, _, a_b_name, a_b_name",
            "2, --, a--b--name, name",
            "1, _, _name, name",
            "0, _, a_name, a_name"})
    void dropsLeadingSegments(int count, String separator, String name, String expected) {
        UnaryOperator<String> normalizer = CountingLifecycleListener.dropLeadingSegments(count, separator);

        assertThat(normalizer.apply(name)).isEqualTo(expected);
    }

    @Test
    void refusesSegmentsItCannotDrop() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CountingLifecycleListener.dropLeadingSegments(-1, "_"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> CountingLifecycleListener.dropLeadingSegments(1, ""));
        assertThatNullPointerException().isThrownBy(() -> new CountingLifecycleListener(null));
        assertThatNullPointerException().isThrownBy(() -> new CountingLifecycleListener(this::count, null));
    }
}
