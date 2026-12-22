/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

import lombok.EqualsAndHashCode;

/** A secret with one value: <code>{"secret": "..."}</code>. */
@EqualsAndHashCode
public final class SimpleSecret {

    private final String secret;

    public SimpleSecret(String secret) {
        this.secret = Objects.requireNonNull(secret, "secret");
    }

    public String getSecret() {
        return secret;
    }

    @Override
    public String toString() {
        return "SimpleSecret{secret=" + SecretMask.mask(secret) + "}";
    }
}
