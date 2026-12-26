/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

/** Builds the executors of one configuration and refreshes them by secret name. */
final class DefaultSecretService implements SecretService {

    private final Function<String, @Nullable String> propertySource;
    private final Optional<ExternalSecrets> externalSecrets;
    private final SecretLifecycleListener lifecycleListener;
    private final RefreshPolicy refresh;
    private final Clock clock;
    private final DoubleSupplier random;
    private final ExecutorRegistry registry = new ExecutorRegistry();

    DefaultSecretService(
            Function<String, @Nullable String> propertySource,
            Optional<ExternalSecrets> externalSecrets,
            SecretLifecycleListener lifecycleListener,
            RefreshPolicy refresh,
            Clock clock,
            DoubleSupplier random) {
        this.propertySource = propertySource;
        this.externalSecrets = externalSecrets;
        this.lifecycleListener = lifecycleListener;
        this.refresh = refresh;
        this.clock = clock;
        this.random = random;
    }

    @Override
    public SecretExecutorBuilder<Map<String, String>> executorBuilderFor(String propertyName) {
        return builder(propertyName, SecretParser.ofStringMap());
    }

    @Override
    public <T> SecretExecutorBuilder<T> executorBuilderFor(String propertyName, Class<T> secretType) {
        return builder(propertyName, SecretParser.of(Objects.requireNonNull(secretType, "secretType")));
    }

    @Override
    public int updateLatest(String secretName) {
        return registry.updateLatest(Objects.requireNonNull(secretName, "secretName"));
    }

    private <T> SecretExecutorBuilder<T> builder(String propertyName, SecretParser<T> parser) {
        return new DefaultSecretExecutorBuilder<>(this,
                new ExecutorSettings<>(Objects.requireNonNull(propertyName, "propertyName"), parser, null, secret -> { },
                        refresh));
    }

    <T> SecretExecutor<T> build(ExecutorSettings<T> settings) {
        String property = settings.propertyName();
        String reference = propertySource.apply(property);
        if (reference == null) {
            throw new IllegalStateException("The property has no value: " + property);
        }
        return externalSecrets
                .filter(external -> reference.startsWith(external.referencePrefix()))
                .map(external -> external(settings, external, reference))
                .orElseGet(() -> inline(settings, reference));
    }

    private <T> SecretExecutor<T> inline(ExecutorSettings<T> settings, String json) {
        T value = settings.parser().parse(settings.propertyName(), json);
        ExecutorLock lock = new ExecutorLock();
        LifecycleEvents events = new LifecycleEvents(lifecycleListener, lock);
        UpdateNotifier<T> notifier = new UpdateNotifier<>(settings.propertyName(), settings.updateListener(), events);
        return new FixedSecretExecutor<>(value, notifier::notifyOf, lock);
    }

    private <T> SecretExecutor<T> external(
            ExecutorSettings<T> settings, ExternalSecrets external, String reference) {
        String secretName = reference.substring(external.referencePrefix().length());
        if (secretName.isEmpty()) {
            throw new IllegalArgumentException("The property's reference has no secret name: " + settings.propertyName());
        }
        ExecutorLock lock = new ExecutorLock();
        LifecycleEvents events = new LifecycleEvents(lifecycleListener, lock);
        RefreshTimer timer = new RefreshTimer(settings.refresh(), clock, random);
        SecretSource<T> source = new SecretSource<>(secretName, external.fetcher(), settings.parser(), timer, events);
        UpdateNotifier<T> notifier = new UpdateNotifier<>(secretName, settings.updateListener(), events);
        SecretCache<T> cache = new SecretCache<>(source, timer, notifier, events, lock);
        Class<? extends Exception> trigger = settings.trigger();
        SecretExecutor<T> executor = trigger == null
                ? new PlainSecretExecutor<>(cache, lock)
                : new RotationAwareSecretExecutor<>(trigger, source, cache, events, lock);
        registry.register(secretName, executor);
        return executor;
    }
}
