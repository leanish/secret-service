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
    private final RefreshTimer timer;
    private final LifecycleEvents events;

    SecretSource(
            String secretName, StoreFetcher fetcher, SecretParser<T> parser, RefreshTimer timer, LifecycleEvents events) {
        this.secretName = secretName;
        this.fetcher = fetcher;
        this.parser = parser;
        this.timer = timer;
        this.events = events;
    }

    String secretName() {
        return secretName;
    }

    SecretVersion<T> current() {
        Answer answer = fetcher.fetch(secretName, Stage.CURRENT);
        SecretVersion<T> version = answer.secret()
                .map(this::parse)
                .orElseThrow(() -> new UnknownSecretException(secretName));
        timer.restart(answer.fetchedAt());
        events.latestRetrieved(secretName);
        return version;
    }

    Optional<SecretVersion<T>> previous() {
        Optional<SecretVersion<T>> version = fetcher.fetch(secretName, Stage.PREVIOUS).secret().map(this::parse);
        version.ifPresent(present -> events.previousRetrieved(secretName));
        return version;
    }

    private SecretVersion<T> parse(StoredSecret stored) {
        return new SecretVersion<>(secretName, stored, parser.parse(secretName, stored.payload()));
    }
}
