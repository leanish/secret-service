/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.List;

/**
 * Refreshing a secret by name failed for at least one executor. The first failure is the cause and the others are
 * suppressed exceptions.
 */
public final class SecretRefreshException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    SecretRefreshException(String secretName, List<Exception> failures) {
        super("Not every executor could refresh the secret: " + secretName, failures.getFirst());
        failures.stream().skip(1).forEach(this::addSuppressed);
    }
}
