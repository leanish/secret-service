/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

/**
 * A secret's payload exactly as stored, not parsed and possibly not JSON. For code with its own strict format, which has
 * to check it itself.
 */
public record RawSecret(String value) {

    public RawSecret {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
        return "RawSecret{value=" + SecretMask.mask(value) + "}";
    }
}
