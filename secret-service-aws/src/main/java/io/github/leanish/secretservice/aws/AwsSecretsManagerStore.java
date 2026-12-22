/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.aws;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.leanish.secretservice.InvalidSecretFormatException;
import io.github.leanish.secretservice.SecretStore;
import io.github.leanish.secretservice.StoredSecret;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueResponse;
import software.amazon.awssdk.services.secretsmanager.model.ResourceNotFoundException;

/**
 * Reads secrets from AWS Secrets Manager, by name or full ARN. A secret or stage that doesn't exist is reported as
 * absent; any other failure of the SDK, such as denied access or throttling, reaches the caller unchanged.
 */
public final class AwsSecretsManagerStore implements SecretStore, AutoCloseable {

    /** How long a call may take, with all its retries, with the client {@link #create()} makes. */
    public static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(10);

    private final SecretsManagerClient client;
    /** Whether closing this store still has to close the client. */
    private final AtomicBoolean closesClient;

    /** Reads with the caller's client, which the caller closes. Give it a finite call timeout. */
    public AwsSecretsManagerStore(SecretsManagerClient client) {
        this(Objects.requireNonNull(client, "client"), false);
    }

    AwsSecretsManagerStore(SecretsManagerClient client, boolean closesClient) {
        this.client = client;
        this.closesClient = new AtomicBoolean(closesClient);
    }

    /**
     * Reads with a client made from the SDK's default region and credentials, whose calls take at most
     * {@link #DEFAULT_CALL_TIMEOUT}. Closing the store closes it.
     */
    public static AwsSecretsManagerStore create() {
        return new AwsSecretsManagerStore(defaultClient(), true);
    }

    static SecretsManagerClient defaultClient() {
        return SecretsManagerClient.builder()
                .overrideConfiguration(configuration -> configuration.apiCallTimeout(DEFAULT_CALL_TIMEOUT))
                .build();
    }

    @Override
    public Optional<StoredSecret> getCurrent(String secretName) {
        return get(secretName, "AWSCURRENT");
    }

    @Override
    public Optional<StoredSecret> getPrevious(String secretName) {
        return get(secretName, "AWSPREVIOUS");
    }

    /** Closes the client if this store made it. Closing twice does nothing more. */
    @Override
    public void close() {
        if (closesClient.getAndSet(false)) {
            client.close();
        }
    }

    private Optional<StoredSecret> get(String secretName, String stage) {
        Objects.requireNonNull(secretName, "secretName");
        GetSecretValueResponse response;
        try {
            response = client.getSecretValue(request -> request.secretId(secretName).versionStage(stage));
        } catch (ResourceNotFoundException e) {
            return Optional.empty();
        }
        if (response.secretString() == null) {
            throw new InvalidSecretFormatException(secretName);
        }
        return Optional.of(new StoredSecret(response.secretString(), response.createdDate()));
    }
}
