/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;

/**
 * For an action to say that the remote side rejected the secret; see {@link SecretExecutorBuilder#withAutoUpdateOn}. The
 * library never throws it. A cause is kept as a {@link RedactedException}, since it may quote the secret.
 */
public class IllegalSecretException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    public IllegalSecretException() { }

    public IllegalSecretException(String message) {
        super(Objects.requireNonNull(message, "message"));
    }

    public IllegalSecretException(Throwable cause) {
        super(RedactedException.of(cause));
    }

    public IllegalSecretException(String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), RedactedException.of(cause));
    }
}
