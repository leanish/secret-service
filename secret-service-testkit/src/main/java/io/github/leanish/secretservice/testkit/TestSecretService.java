/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.testkit;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import io.github.leanish.secretservice.SecretAction;
import io.github.leanish.secretservice.SecretExecutor;
import io.github.leanish.secretservice.SecretExecutorBuilder;
import io.github.leanish.secretservice.SecretService;
import io.github.leanish.secretservice.SecretUpdateListener;

/**
 * A {@link SecretService} over values a test provides, without a store or JSON. Its executors never change their value,
 * so {@link SecretExecutorBuilder#withAutoUpdateOn} and refreshing have no effect. An update listener is told the value
 * once, on the first run or {@code updateLatest()}; unlike in the real service, an exception it throws reaches the test.
 */
public final class TestSecretService implements SecretService {

    private final Function<String, Optional<Object>> values;

    private TestSecretService(Function<String, Optional<Object>> values) {
        this.values = values;
    }

    /** Every property has this secret. */
    public static SecretService ofValue(Object value) {
        Objects.requireNonNull(value, "value");
        return new TestSecretService(propertyName -> Optional.of(value));
    }

    /** Each property has its own secret, and the ones that aren't here have none. */
    public static SecretService ofProperties(Map<String, ?> valueByPropertyName) {
        Map<String, Object> values = Map.copyOf(valueByPropertyName);
        return new TestSecretService(propertyName -> Optional.ofNullable(values.get(propertyName)));
    }

    /** {@inheritDoc} Building the executor fails when the property's value isn't a map. */
    @Override
    @SuppressWarnings("unchecked") // the test says what its map holds
    public SecretExecutorBuilder<Map<String, String>> executorBuilderFor(String propertyName) {
        return new Builder<>(propertyName, (Class<Map<String, String>>) (Class<?>) Map.class, secret -> { });
    }

    /** {@inheritDoc} Building the executor fails when the property's value isn't of this type. */
    @Override
    public <T> SecretExecutorBuilder<T> executorBuilderFor(String propertyName, Class<T> secretType) {
        return new Builder<>(propertyName, Objects.requireNonNull(secretType, "secretType"), secret -> { });
    }

    /** Does nothing: no executor here reads from a store. */
    @Override
    public int updateLatest(String secretName) {
        Objects.requireNonNull(secretName, "secretName");
        return 0;
    }

    private final class Builder<T> implements SecretExecutorBuilder<T> {

        private final String propertyName;
        private final Class<T> secretType;
        private final SecretUpdateListener<? super T> updateListener;

        Builder(String propertyName, Class<T> secretType, SecretUpdateListener<? super T> updateListener) {
            this.propertyName = Objects.requireNonNull(propertyName, "propertyName");
            this.secretType = secretType;
            this.updateListener = updateListener;
        }

        @Override
        public SecretExecutorBuilder<T> withAutoUpdateOn(Class<? extends Exception> trigger) {
            Objects.requireNonNull(trigger, "trigger");
            return this;
        }

        @Override
        public SecretExecutorBuilder<T> withUpdateListener(SecretUpdateListener<? super T> listener) {
            return new Builder<>(propertyName, secretType, Objects.requireNonNull(listener, "listener"));
        }

        @Override
        public SecretExecutorBuilder<T> withRefreshInterval(Duration interval) {
            if (!interval.isPositive()) {
                throw new IllegalArgumentException("The refresh interval isn't positive: " + interval);
            }
            return this;
        }

        @Override
        public SecretExecutor<T> build() {
            Object value = values.apply(propertyName).orElseThrow(
                    () -> new IllegalStateException("The property has no value: " + propertyName));
            if (!secretType.isInstance(value)) {
                throw new IllegalArgumentException("The property's value isn't a " + secretType.getName() + " but a "
                        + value.getClass().getName() + ": " + propertyName);
            }
            return new Executor<>(secretType.cast(value), updateListener);
        }
    }

    private static final class Executor<T> implements SecretExecutor<T> {

        private final T value;
        private final SecretUpdateListener<? super T> updateListener;
        private boolean notified;

        Executor(T value, SecretUpdateListener<? super T> updateListener) {
            this.value = value;
            this.updateListener = updateListener;
        }

        @Override
        public <R extends @Nullable Object, E extends Exception> R run(SecretAction<? super T, R, E> action) throws E {
            Objects.requireNonNull(action, "action");
            updateLatest();
            return action.apply(value);
        }

        @Override
        public synchronized void updateLatest() {
            if (!notified) {
                notified = true;
                updateListener.onUpdate(value);
            }
        }
    }
}
