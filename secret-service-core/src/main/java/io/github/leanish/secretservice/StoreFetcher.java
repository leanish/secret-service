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
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;

/**
 * Reads secrets from the store for every executor of a service. Fetches of the same secret and stage at the same time
 * share one store call, and so do later ones within the minimum refetch interval after it.
 */
final class StoreFetcher {

    private final SecretStore store;
    private final Duration minRefetchInterval;
    private final Clock clock;
    private final ConcurrentMap<Key, Fetch> fetches = new ConcurrentHashMap<>();
    private final AtomicLong started = new AtomicLong();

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

    /**
     * What the store said and when it finished saying it.
     *
     * @param order grows with each store call for one secret and stage, which the time doesn't when the clock goes back
     */
    record Answer(Optional<StoredSecret> secret, Instant fetchedAt, long order) { }

    private record Key(String secretName, Stage stage) { }

    private final class Fetch {

        private final Key key;
        private final long order = started.incrementAndGet();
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
            try {
                Optional<StoredSecret> secret = askStore();
                return new Answer(secret, finish(), order);
            } finally {
                // Later fetches can only reuse what has a finishing time: anything else would look unfinished forever.
                if (finishedAt == null) {
                    fetches.remove(key, this);
                }
            }
        }

        private Optional<StoredSecret> askStore() {
            try {
                return switch (key.stage()) {
                    case CURRENT -> store.getCurrent(key.secretName());
                    case PREVIOUS -> store.getPrevious(key.secretName());
                };
            } catch (Exception e) {
                finishWithoutFailing();
                throw e;
            }
        }

        private void finishWithoutFailing() {
            try {
                finish();
            } catch (RuntimeException e) {
                // The clock failed after the store did, and the store's exception is the one to tell.
            }
        }

        private Instant finish() {
            Instant now = clock.instant();
            if (!minRefetchInterval.isZero()) {
                finishedAt = now;
            }
            return now;
        }
    }
}
