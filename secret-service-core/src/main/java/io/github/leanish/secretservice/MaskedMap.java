/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.AbstractMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

/** A map of secret values that can't be changed and doesn't show them. */
final class MaskedMap extends AbstractMap<String, String> {

    private final Map<String, String> values;

    MaskedMap(Map<String, String> values) {
        this.values = Map.copyOf(values);
    }

    @Override
    public Set<Entry<String, String>> entrySet() {
        return values.entrySet();
    }

    @Override
    public @Nullable String get(@Nullable Object key) {
        return key == null ? null : values.get(key);
    }

    @Override
    public boolean containsKey(@Nullable Object key) {
        return key != null && values.containsKey(key);
    }

    @Override
    public String toString() {
        return values.keySet().stream()
                .map(key -> key + "=" + SecretMask.mask(values.get(key)))
                .collect(Collectors.joining(", ", "{", "}"));
    }
}
