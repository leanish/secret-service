/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Duration;
import java.util.Objects;

/** Collects an executor's settings; the service builds it. */
record DefaultSecretExecutorBuilder<T>(DefaultSecretService service, ExecutorSettings<T> settings)
        implements SecretExecutorBuilder<T> {

    @Override
    public SecretExecutorBuilder<T> withAutoUpdateOn(Class<? extends Exception> trigger) {
        return with(settings.withTrigger(Objects.requireNonNull(trigger, "trigger")));
    }

    @Override
    public SecretExecutorBuilder<T> withUpdateListener(SecretUpdateListener<? super T> listener) {
        return with(settings.withUpdateListener(Objects.requireNonNull(listener, "listener")));
    }

    @Override
    public SecretExecutorBuilder<T> withRefreshInterval(Duration interval) {
        SecretServiceBuilder.requirePositive(interval);
        return with(settings.withRefresh(settings.refresh().withInterval(interval)));
    }

    @Override
    public SecretExecutor<T> build() {
        return service.build(settings);
    }

    private SecretExecutorBuilder<T> with(ExecutorSettings<T> changed) {
        return new DefaultSecretExecutorBuilder<>(service, changed);
    }
}
