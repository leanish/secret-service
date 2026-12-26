/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Optional;

import io.github.leanish.secretservice.StoreFetcher.Answer;
import io.github.leanish.secretservice.StoreFetcher.Stage;

/** Reads the versions of one secret as one type. */
final class SecretSource<T> {

    private final String secretName;
    private final StoreFetcher fetcher;
    private final SecretParser<T> parser;
    private final LifecycleEvents events;

    SecretSource(
            String secretName, StoreFetcher fetcher, SecretParser<T> parser, LifecycleEvents events) {
        this.secretName = secretName;
        this.fetcher = fetcher;
        this.parser = parser;
        this.events = events;
    }

    String secretName() {
        return secretName;
    }

    SecretVersion<T> current() {
        SecretVersion<T> version = read(Stage.CURRENT).orElseThrow(() -> new UnknownSecretException(secretName));
        events.latestRetrieved(secretName);
        return version;
    }

    Optional<SecretVersion<T>> previous() {
        Optional<SecretVersion<T>> version = read(Stage.PREVIOUS);
        version.ifPresent(present -> events.previousRetrieved(secretName));
        return version;
    }

    private Optional<SecretVersion<T>> read(Stage stage) {
        Answer answer = fetcher.fetch(secretName, stage);
        return answer.secret().map(stored ->
                new SecretVersion<>(secretName, stored, parser.parse(secretName, stored.payload()), answer.fetchedAt()));
    }
}
