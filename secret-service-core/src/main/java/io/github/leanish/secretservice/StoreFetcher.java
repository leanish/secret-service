/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.jspecify.annotations.Nullable;

/**
 * Reads secrets from the store for every executor of a service. Fetches of the same version at the same time share one
 * store call, and so do later ones within the minimum refetch interval after it.
 */
final class StoreFetcher {

    private final SecretStore store;
    private final Duration minRefetchInterval;
    private final Clock clock;
    private final ConcurrentMap<Key, Fetch> fetches = new ConcurrentHashMap<>();

    StoreFetcher(SecretStore store, Duration minRefetchInterval, Clock clock) {
        this.store = store;
        this.minRefetchInterval = minRefetchInterval;
        this.clock = clock;
    }

    Answer fetch(String secretName, Stage stage) {
        return fetches.compute(new Key(secretName, stage),
                (key, last) -> last != null && last.isReusable() ? last : new Fetch(key)).answer.get();
    }

    enum Stage { CURRENT, PREVIOUS }

    /** What the store said and when it finished saying it. */
    record Answer(Optional<StoredSecret> secret, Instant fetchedAt) { }

    private record Key(String secretName, Stage stage) { }

    private final class Fetch {

        private final Key key;
        private final SharedCall<Answer> answer;
        private volatile @Nullable Instant finishedAt;

        Fetch(Key key) {
            this.key = key;
            this.answer = new SharedCall<>(key.secretName(), this::callStore);
        }

        boolean isReusable() {
            Instant finished = finishedAt;
            return finished == null
                    || Duration.between(finished, clock.instant()).compareTo(minRefetchInterval) < 0;
        }

        private Answer callStore() {
            Optional<StoredSecret> secret;
            try {
                secret = switch (key.stage()) {
                    case CURRENT -> store.getCurrent(key.secretName());
                    case PREVIOUS -> store.getPrevious(key.secretName());
                };
            } finally {
                finish();
            }
            return new Answer(secret, clock.instant());
        }

        private void finish() {
            if (minRefetchInterval.isZero()) {
                // Nothing may reuse the answer, whatever the clock does next, nor keep its payload in memory.
                fetches.remove(key, this);
            }
            finishedAt = clock.instant();
        }
    }
}
