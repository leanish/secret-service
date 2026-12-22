/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import io.github.leanish.secretservice.StoredSecret;

class InMemorySecretStoreTest {

    private final InMemorySecretStore store = new InMemorySecretStore();

    @Test
    void keepsTheReplacedVersionOnARotation() {
        store.put("orders", "first");
        StoredSecret first = store.getCurrent("orders").orElseThrow();
        assertThat(store.getPrevious("orders")).isEmpty();

        store.rotate("orders", "second");

        assertThat(store.getPrevious("orders")).contains(first);
        StoredSecret second = store.getCurrent("orders").orElseThrow();
        assertThat(second.payload()).isEqualTo("second");
        assertThat(second.createdAt()).isAfter(first.createdAt());
        assertThat(store.currentFetches("orders")).isEqualTo(2);
        assertThat(store.previousFetches("orders")).isEqualTo(2);
    }

    @Test
    void replacesTheCurrentVersionAlone() {
        store.put("orders", "first");
        store.rotate("orders", "second");

        store.put("orders", "third");

        assertThat(store.getCurrent("orders")).get().extracting(StoredSecret::payload).isEqualTo("third");
        assertThat(store.getPrevious("orders")).get().extracting(StoredSecret::payload).isEqualTo("first");
    }

    @Test
    void removesBothVersions() {
        store.put("orders", "first");
        store.rotate("orders", "second");

        store.remove("orders");

        assertThat(store.getCurrent("orders")).isEmpty();
        assertThat(store.getPrevious("orders")).isEmpty();
    }

    @Test
    void failsOnceForTheSecretAskedFor() {
        store.put("orders", "first");
        IllegalStateException failure = new IllegalStateException("throttled");
        store.failNext("orders", failure);

        assertThat(store.getCurrent("billing")).isEmpty();
        assertThatThrownBy(() -> store.getCurrent("orders")).isSameAs(failure);
        assertThat(store.getCurrent("orders")).isPresent();
        store.failNext("orders", failure);
        assertThatThrownBy(() -> store.getPrevious("orders")).isSameAs(failure);
        assertThat(store.currentFetches("orders")).isEqualTo(2);
    }
}
