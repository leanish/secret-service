/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

/**
 * Stands in for an exception that may quote a secret: only the original's class name, as the message, and its stack trace
 * are kept. The stack trace is copied as it is: the one the JVM fills in names only code, but code can set any other.
 */
public final class RedactedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private RedactedException(Throwable original) {
        super(original.getClass().getName());
        setStackTrace(original.getStackTrace());
    }

    /** Stands in for the given exception, which isn't referenced. */
    public static RedactedException of(Throwable original) {
        return new RedactedException(original);
    }
}
