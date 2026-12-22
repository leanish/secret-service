/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

/**
 * A problem with what a store returned, or a store failure that another caller already received, either while this one
 * waited for the same read or within {@link SecretServiceBuilder#minRefetchInterval} after it.
 */
public class SecretStoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SecretStoreException(String message) {
        super(Objects.requireNonNull(message, "message"));
    }

    public SecretStoreException(String message, RedactedException cause) {
        super(Objects.requireNonNull(message, "message"), Objects.requireNonNull(cause, "cause"));
    }
}
