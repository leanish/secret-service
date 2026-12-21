/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

import lombok.EqualsAndHashCode;

/** A user name and its password: <code>{"username": "...", "password": "..."}</code>. */
@EqualsAndHashCode
public final class CredentialsSecret {

    private final String username;
    private final String password;

    public CredentialsSecret(String username, String password) {
        this.username = Objects.requireNonNull(username, "username");
        this.password = Objects.requireNonNull(password, "password");
    }

    public String getUsername() {
        return username;
    }

    public String getPassword() {
        return password;
    }

    @Override
    public String toString() {
        return "CredentialsSecret{username=" + SecretMask.mask(username)
                + ", password=" + SecretMask.mask(password) + "}";
    }
}
