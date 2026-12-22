/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import org.jspecify.annotations.Nullable;

/** Renders secret values without showing any of their characters. */
public final class SecretMask {

    private SecretMask() { }

    /** {@code ...} for any value and {@code <null>} for null. */
    public static String mask(@Nullable Object value) {
        return value == null ? "<null>" : "...";
    }
}
