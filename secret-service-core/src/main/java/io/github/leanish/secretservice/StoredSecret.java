/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Instant;
import java.util.Objects;

/** One version of a secret as a store returns it. Its {@code toString} masks the payload. */
public record StoredSecret(String payload, Instant createdAt) {

    public StoredSecret {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    @Override
    public String toString() {
        return "StoredSecret{payload=" + SecretMask.mask(payload) + ", createdAt=" + createdAt + "}";
    }
}
