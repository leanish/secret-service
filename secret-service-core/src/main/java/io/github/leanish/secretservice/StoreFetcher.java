/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * Reads secrets from the store for every executor of a service. Fetches of the same secret and stage at the same time
 * share one store call.
 */
final class StoreFetcher {

    private final SecretStore store;
    private final Supplier<Moment> now;
    private final ConcurrentMap<Key, Fetch> fetches = new ConcurrentHashMap<>();

    StoreFetcher(SecretStore store, Supplier<Moment> now) {
        this.store = store;
        this.now = now;
    }

    Answer fetch(String secretName, Stage stage) {
        return fetches.computeIfAbsent(new Key(secretName, stage), Fetch::new).answer.get();
    }

    enum Stage { CURRENT, PREVIOUS }

    /** What the store said and when it finished saying it. */
    record Answer(Optional<StoredSecret> secret, Moment fetchedAt) { }

    private record Key(String secretName, Stage stage) { }

    private final class Fetch {

        private final Key key;
        private final SharedCall<Answer> answer;

        Fetch(Key key) {
            this.key = key;
            this.answer = new SharedCall<>(key.secretName(), this::callStore);
        }

        private Answer callStore() {
            try {
                return new Answer(askStore(), now.get());
            } finally {
                fetches.remove(key, this);
            }
        }

        private Optional<StoredSecret> askStore() {
            return switch (key.stage()) {
                case CURRENT -> store.getCurrent(key.secretName());
                case PREVIOUS -> store.getPrevious(key.secretName());
            };
        }
    }
}
