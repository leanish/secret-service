/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.testkit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import io.github.leanish.secretservice.RedactedException;
import io.github.leanish.secretservice.SecretVersionInfo;
import io.github.leanish.secretservice.testkit.RecordingLifecycleListener.EventType;

class RecordingLifecycleListenerTest {

    @Test
    void recordsEveryEventInOrder() {
        RecordingLifecycleListener listener = new RecordingLifecycleListener();
        SecretVersionInfo version = new SecretVersionInfo("orders", Instant.EPOCH);
        RedactedException failure = RedactedException.of(new IllegalStateException());

        listener.onLatestRetrieved("orders");
        listener.onPreviousRetrieved("orders");
        listener.onFreshlyRetrievedSuccess(version);
        listener.onFreshlyRetrievedFailure(version);
        listener.onCachedSuccess(version);
        listener.onCachedFailure(version);
        listener.onUpdateListenerFailure("orders", failure);
        listener.onTimedRefreshFailure("orders", failure);
        listener.onStaleVersionDropped("orders", failure);

        assertThat(listener.eventTypes()).containsExactly(EventType.values());
        assertThat(listener.events()).allSatisfy(event -> assertThat(event.name()).isEqualTo("orders"));
        assertThat(listener.events().subList(2, 6)).allSatisfy(event -> assertThat(event.version()).contains(version));
        assertThat(listener.events().subList(6, 9)).allSatisfy(event -> assertThat(event.failure()).contains(failure));

        listener.clear();
        assertThat(listener.events()).isEmpty();
    }
}
