/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Stream;

/** The executors of each stored secret, in the order they were built. Being here doesn't keep an executor alive. */
final class ExecutorRegistry {

    private final ConcurrentMap<String, List<WeakReference<SecretExecutor<?>>>> executors = new ConcurrentHashMap<>();

    void register(String secretName, SecretExecutor<?> executor) {
        WeakReference<SecretExecutor<?>> added = new WeakReference<>(executor);
        executors.merge(secretName, List.of(added), (registered, addition) -> Stream
                .concat(registered.stream().filter(reference -> !reference.refersTo(null)), addition.stream())
                .toList());
    }

    /** Refreshes all of them, however many fail, and returns how many there were. */
    int updateLatest(String secretName) {
        List<? extends SecretExecutor<?>> inUse = inUse(secretName);
        List<Exception> failures = new ArrayList<>();
        for (SecretExecutor<?> executor : inUse) {
            try {
                executor.updateLatest();
            } catch (Exception e) {
                failures.add(e);
            }
        }
        if (!failures.isEmpty()) {
            throw new SecretRefreshException(secretName, failures);
        }
        return inUse.size();
    }

    private List<? extends SecretExecutor<?>> inUse(String secretName) {
        return executors.getOrDefault(secretName, List.of()).stream()
                .map(WeakReference::get)
                .filter(Objects::nonNull)
                .toList();
    }
}
