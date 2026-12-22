/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

/** A secret's payload can't be read as the requested type. The message only names the secret, or its property. */
public final class InvalidSecretFormatException extends SecretStoreException {

    private static final long serialVersionUID = 1L;

    /** For a payload that isn't there at all, such as a binary secret's. */
    public InvalidSecretFormatException(String name) {
        super(message(name));
    }

    InvalidSecretFormatException(String name, RedactedException cause) {
        super(message(name), cause);
    }

    private static String message(String name) {
        return "The secret doesn't have the expected format: " + name;
    }
}
