/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Instant;
import java.util.Objects;

/** Which version of a secret an event is about: the secret's name and when the version was created. */
public record SecretVersionInfo(String name, Instant createdAt) {

    public SecretVersionInfo {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
