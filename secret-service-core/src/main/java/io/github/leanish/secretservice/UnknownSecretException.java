/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

/** The store has no current version of the secret the message names. */
public final class UnknownSecretException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    UnknownSecretException(String secretName) {
        super("Unknown secret: " + secretName);
    }
}
