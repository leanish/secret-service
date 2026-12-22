/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** A call about one secret that is made once, by the first caller that needs it; the others wait for its result. */
final class SharedCall<V> {

    private final String secretName;
    private final Supplier<V> call;
    private final AtomicBoolean started = new AtomicBoolean();
    private final CompletableFuture<Outcome<V>> outcome = new CompletableFuture<>();

    SharedCall(String secretName, Supplier<V> call) {
        this.secretName = secretName;
        this.call = call;
    }

    /**
     * The call's result. When it fails, whoever made it gets the original exception and each of the others a new one,
     * because an exception isn't safe to share between threads that may add to it.
     */
    V get() {
        return started.compareAndSet(false, true) ? make() : await();
    }

    private V make() {
        Outcome<V> made = new Outcome<>(Optional.empty(), Optional.empty());
        try {
            V value = call.get();
            made = new Outcome<>(Optional.of(value), Optional.empty());
            return value;
        } catch (Exception e) {
            made = new Outcome<>(Optional.empty(), Optional.of(e));
            throw e;
        } finally {
            // Also after an error, which must not leave the others waiting.
            outcome.complete(made);
        }
    }

    private V await() {
        Outcome<V> made = outcome.join();
        return made.value().orElseThrow(() -> failure(made));
    }

    private SecretStoreException failure(Outcome<V> made) {
        String message = "The last read of the secret failed: " + secretName;
        return made.exception()
                .map(exception -> new SecretStoreException(message, RedactedException.of(exception)))
                .orElseGet(() -> new SecretStoreException(message));
    }

    /**
     * What a call ended with: a value, an exception, or neither after an error. The future never fails itself, because it
     * would treat some of the exceptions a store may throw as its own.
     */
    private record Outcome<V>(Optional<V> value, Optional<Exception> exception) { }
}
