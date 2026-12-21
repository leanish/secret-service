/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.testkit;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.leanish.secretservice.SecretStore;
import io.github.leanish.secretservice.StoredSecret;

/**
 * A store whose secrets a test sets, rotates and breaks, and that counts its calls. Each version it creates is one second
 * newer than the last, starting on 2026-01-01, whatever the time is.
 */
public final class InMemorySecretStore implements SecretStore {

    private final Map<String, Entry> entries = new HashMap<>();
    private Instant lastCreation = Instant.parse("2026-01-01T00:00:00Z");

    /** Sets the current version, leaving the previous one as it is. */
    public synchronized void put(String secretName, String payload) {
        entry(secretName).current = newVersion(payload);
    }

    /** Makes the current version the previous one and sets a new current version. */
    public synchronized void rotate(String secretName, String payload) {
        Entry entry = entry(secretName);
        entry.previous = entry.current;
        entry.current = newVersion(payload);
    }

    /** Removes both versions. The secret's counters stay. */
    public synchronized void remove(String secretName) {
        Entry entry = entry(secretName);
        entry.current = null;
        entry.previous = null;
    }

    /** Makes the next fetch of the secret, of either version, fail with this exception. */
    public synchronized void failNext(String secretName, RuntimeException failure) {
        entry(secretName).nextFailure = Objects.requireNonNull(failure, "failure");
    }

    /** How many times the current version was asked for. */
    public synchronized int currentFetches(String secretName) {
        return entry(secretName).currentFetches;
    }

    /** How many times the previous version was asked for. */
    public synchronized int previousFetches(String secretName) {
        return entry(secretName).previousFetches;
    }

    @Override
    public synchronized Optional<StoredSecret> getCurrent(String secretName) {
        Entry entry = entry(secretName);
        entry.currentFetches++;
        entry.failIfAsked();
        return Optional.ofNullable(entry.current);
    }

    @Override
    public synchronized Optional<StoredSecret> getPrevious(String secretName) {
        Entry entry = entry(secretName);
        entry.previousFetches++;
        entry.failIfAsked();
        return Optional.ofNullable(entry.previous);
    }

    private Entry entry(String secretName) {
        return entries.computeIfAbsent(Objects.requireNonNull(secretName, "secretName"), name -> new Entry());
    }

    private StoredSecret newVersion(String payload) {
        lastCreation = lastCreation.plusSeconds(1);
        return new StoredSecret(payload, lastCreation);
    }

    private static final class Entry {

        private @Nullable StoredSecret current;
        private @Nullable StoredSecret previous;
        private @Nullable RuntimeException nextFailure;
        private int currentFetches;
        private int previousFetches;

        void failIfAsked() {
            if (nextFailure != null) {
                RuntimeException failure = nextFailure;
                nextFailure = null;
                throw failure;
            }
        }
    }
}
