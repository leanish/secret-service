/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Map;

/**
 * Turns configuration properties into executors that run code with a secret.
 *
 * <p>A property holds either the secret itself (an <em>inline</em> value, JSON except for {@link RawSecret}) or a
 * configured prefix followed by the secret's name in a {@link SecretStore} (an <em>external reference</em>). Build an
 * executor once, in the constructor of the component that needs the secret, and keep it: each one of a stored secret
 * starts empty and is registered for refresh by name.
 *
 * <p>Implementations are safe for concurrent use.
 */
public interface SecretService {

    /** Starts configuring a service. */
    static SecretServiceBuilder builder() {
        return new SecretServiceBuilder();
    }

    /**
     * An executor builder for a secret that is a JSON object of strings. The map can't be changed and its
     * {@code toString} masks the values.
     */
    SecretExecutorBuilder<Map<String, String>> executorBuilderFor(String propertyName);

    /**
     * An executor builder for a typed secret: {@link SimpleSecret}, {@link CredentialsSecret}, {@link JwtSecret},
     * {@link RawSecret}, or any class Jackson can bind from a JSON object with snake_case names. One instance of a custom
     * type is shared by concurrent actions, so make it immutable, and give it a {@code toString} that masks its values
     * ({@link SecretMask}).
     */
    <T> SecretExecutorBuilder<T> executorBuilderFor(String propertyName, Class<T> secretType);

    /**
     * Calls {@link SecretExecutor#updateLatest()} on every executor in use for a secret, in the order they were built.
     *
     * @param secretName the secret's name in the store (the reference without its prefix), not a property name
     * @return how many executors were refreshed; 0 when nothing uses that name
     * @throws SecretRefreshException when at least one executor failed, after trying all of them
     */
    int updateLatest(String secretName);
}
