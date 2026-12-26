/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

import io.github.leanish.secretservice.testkit.InMemorySecretStore;

/**
 * One stored secret whose versions are {@code v1}, {@code v2} and so on, and everything a service reports about it, in
 * order: lifecycle events with the version they are about, and what the update listener got.
 */
final class Scenario implements SecretLifecycleListener {

    static final String SECRET = "orders_api_key";
    static final String PROPERTY = "orders.api-key";
    static final String PREFIX = "stored:";
    private static final Instant BEFORE_THE_FIRST_VERSION = Instant.parse("2026-01-01T00:00:00Z");

    private final InMemorySecretStore store = new InMemorySecretStore();
    private final TestClock clock = new TestClock();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private int versions;

    InMemorySecretStore store() {
        return store;
    }

    TestClock clock() {
        return clock;
    }

    SecretServiceBuilder serviceBuilder() {
        return SecretService.builder()
                .propertySource(name -> PREFIX + SECRET)
                .store(store)
                .externalReferencePrefix(PREFIX)
                .lifecycleListener(this)
                .clock(clock)
                .nanoTime(clock::nanoTime)
                .random(() -> 0.5);
    }

    SecretExecutor<SimpleSecret> plain() {
        return plain(service -> service);
    }

    SecretExecutor<SimpleSecret> plain(UnaryOperator<SecretServiceBuilder> settings) {
        return settings.apply(serviceBuilder()).build().executorBuilderFor(PROPERTY, SimpleSecret.class)
                .withUpdateListener(this::notified)
                .build();
    }

    SecretExecutor<SimpleSecret> rotationAware() {
        return rotationAware(service -> service);
    }

    SecretExecutor<SimpleSecret> rotationAware(UnaryOperator<SecretServiceBuilder> settings) {
        return settings.apply(serviceBuilder()).build().executorBuilderFor(PROPERTY, SimpleSecret.class)
                .withUpdateListener(this::notified)
                .withAutoUpdateOn(Rejected.class)
                .build();
    }

    /** Makes the next version current and the current one previous. */
    void rotate() {
        versions++;
        store.rotate(SECRET, "{\"secret\": \"v" + versions + "\"}");
    }

    /** An action that returns the version it got, and rejects these. */
    static SecretAction<SimpleSecret, String, Rejected> rejecting(String... rejected) {
        return secret -> {
            if (List.of(rejected).contains(secret.getSecret())) {
                throw new Rejected(secret.getSecret());
            }
            return secret.getSecret();
        };
    }

    int currentFetches() {
        return store.currentFetches(SECRET);
    }

    int previousFetches() {
        return store.previousFetches(SECRET);
    }

    /** What was reported since the last call. */
    List<String> takeLog() {
        List<String> taken = List.copyOf(log);
        log.clear();
        return taken;
    }

    void notified(SimpleSecret secret) {
        log.add("notify " + secret.getSecret());
    }

    @Override
    public void onLatestRetrieved(String secretName) {
        log.add("latestRetrieved");
    }

    @Override
    public void onPreviousRetrieved(String secretName) {
        log.add("previousRetrieved");
    }

    @Override
    public void onFreshlyRetrievedSuccess(SecretVersionInfo version) {
        log.add("freshSuccess " + label(version));
    }

    @Override
    public void onFreshlyRetrievedFailure(SecretVersionInfo version) {
        log.add("freshFailure " + label(version));
    }

    @Override
    public void onCachedSuccess(SecretVersionInfo version) {
        log.add("cachedSuccess " + label(version));
    }

    @Override
    public void onCachedFailure(SecretVersionInfo version) {
        log.add("cachedFailure " + label(version));
    }

    @Override
    public void onUpdateListenerFailure(String name, RedactedException failure) {
        log.add("updateListenerFailure " + name + " " + failure.getMessage());
    }

    @Override
    public void onTimedRefreshFailure(String secretName, RedactedException failure) {
        log.add("timedRefreshFailure " + secretName + " " + failure.getMessage());
    }

    @Override
    public void onStaleVersionDropped(String secretName, RedactedException failure) {
        log.add("staleVersionDropped " + secretName + " " + failure.getMessage());
    }

    private static String label(SecretVersionInfo version) {
        return "v" + Duration.between(BEFORE_THE_FIRST_VERSION, version.createdAt()).toSeconds();
    }

    static class Rejected extends Exception {

        private static final long serialVersionUID = 1L;

        Rejected(String message) {
            super(message);
        }
    }
}
