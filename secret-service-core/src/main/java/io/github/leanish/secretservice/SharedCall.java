/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** A call about one secret that is made once, by the first caller that needs it; the others wait for its result. */
final class SharedCall<V> {

    private final String secretName;
    private final Supplier<V> call;
    private final AtomicBoolean started = new AtomicBoolean();
    private final CompletableFuture<V> result = new CompletableFuture<>();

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
        try {
            V value = call.get();
            result.complete(value);
            return value;
        } catch (Exception e) {
            result.completeExceptionally(e);
            throw e;
        } finally {
            // Only matters after an error, which must not leave the others waiting.
            result.completeExceptionally(new IllegalStateException());
        }
    }

    private V await() {
        try {
            return result.join();
        } catch (CompletionException e) {
            Throwable failure = e.getCause() == null ? e : e.getCause();
            throw new SecretStoreException("The last read of the secret failed: " + secretName,
                    RedactedException.of(failure));
        }
    }
}
