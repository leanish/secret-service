/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Map;

/** Where {@link CountingLifecycleListener} counts: one method to connect to a metrics library. */
@FunctionalInterface
public interface MetricSink {

    /** Adds one to the counter with this name and these tags. */
    void increment(String name, Map<String, String> tags);
}
