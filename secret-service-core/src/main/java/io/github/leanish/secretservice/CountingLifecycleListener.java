/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** Counts each kind of event separately, with the secret's name as the tag {@code secretName}. */
public final class CountingLifecycleListener implements SecretLifecycleListener {

    private final MetricSink sink;
    private final UnaryOperator<String> nameNormalizer;

    public CountingLifecycleListener(MetricSink sink) {
        this(sink, UnaryOperator.identity());
    }

    /**
     * Counts under a changed secret name.
     *
     * @param nameNormalizer turns a secret's name into the tag's value; names that give the same value share counters
     */
    public CountingLifecycleListener(MetricSink sink, UnaryOperator<String> nameNormalizer) {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.nameNormalizer = Objects.requireNonNull(nameNormalizer, "nameNormalizer");
    }

    /**
     * A normalizer for names that start with fixed segments: with {@code count} 3 and separator {@code _},
     * {@code region_env_service_name} gives {@code name}. A name with fewer separators is left as it is.
     */
    public static UnaryOperator<String> dropLeadingSegments(int count, String separator) {
        if (count < 0 || separator.isEmpty()) {
            throw new IllegalArgumentException("Negative count or empty separator");
        }
        return name -> {
            int start = 0;
            for (int dropped = 0; dropped < count; dropped++) {
                int next = name.indexOf(separator, start);
                if (next < 0) {
                    return name;
                }
                start = next + separator.length();
            }
            return name.substring(start);
        };
    }

    @Override
    public void onLatestRetrieved(String secretName) {
        count("latestRetrieved", secretName);
    }

    @Override
    public void onPreviousRetrieved(String secretName) {
        count("previousRetrieved", secretName);
    }

    @Override
    public void onFreshlyRetrievedSuccess(SecretVersionInfo version) {
        count("freshlyRetrievedSuccess", version.name());
    }

    @Override
    public void onFreshlyRetrievedFailure(SecretVersionInfo version) {
        count("freshlyRetrievedFailure", version.name());
    }

    @Override
    public void onCachedSuccess(SecretVersionInfo version) {
        count("cachedSuccess", version.name());
    }

    @Override
    public void onCachedFailure(SecretVersionInfo version) {
        count("cachedFailure", version.name());
    }

    @Override
    public void onUpdateListenerFailure(String secretName, RedactedException failure) {
        count("updateListenerFailure", secretName);
    }

    @Override
    public void onTimedRefreshFailure(String secretName, RedactedException failure) {
        count("timedRefreshFailure", secretName);
    }

    @Override
    public void onStaleVersionDropped(String secretName, RedactedException failure) {
        count("staleVersionDropped", secretName);
    }

    private void count(String event, String secretName) {
        sink.increment(event, Map.of("secretName", nameNormalizer.apply(secretName)));
    }
}
