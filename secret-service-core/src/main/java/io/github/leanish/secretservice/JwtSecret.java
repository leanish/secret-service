/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

import lombok.EqualsAndHashCode;

/** A key for signing tokens: <code>{"JWT_SECRET": "..."}</code>. */
@EqualsAndHashCode
public final class JwtSecret {

    private final String secret;

    public JwtSecret(String secret) {
        this.secret = Objects.requireNonNull(secret, "secret");
    }

    public String getSecret() {
        return secret;
    }

    @Override
    public String toString() {
        return "JwtSecret{secret=" + SecretMask.mask(secret) + "}";
    }
}
