/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.localstack.LocalStackContainer;
import org.testcontainers.utility.DockerImageName;

import io.github.leanish.secretservice.IllegalSecretException;
import io.github.leanish.secretservice.SecretExecutor;
import io.github.leanish.secretservice.SecretService;
import io.github.leanish.secretservice.SimpleSecret;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;

@Tag("integration")
@Testcontainers
class AwsSecretsManagerStoreIntegrationTest {

    // Pinned on purpose: this version runs without an auth token (see LocalStack's
    // https://blog.localstack.cloud/2026-upcoming-pricing-changes/ for its policy on later images).
    @Container
    private static final LocalStackContainer LOCALSTACK = new LocalStackContainer(
            DockerImageName.parse("localstack/localstack:4.14.0"))
            .withServices("secretsmanager");

    private SecretsManagerClient client;

    @BeforeEach
    void connect() {
        client = SecretsManagerClient.builder()
                .endpointOverride(LOCALSTACK.getEndpoint())
                .region(Region.of(LOCALSTACK.getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(LOCALSTACK.getAccessKey(), LOCALSTACK.getSecretKey())))
                .build();
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    @Test
    void followsARotation() {
        AwsSecretsManagerStore store = new AwsSecretsManagerStore(client);
        assertThat(store.getCurrent("rotated")).isEmpty();
        client.createSecret(request -> request.name("rotated").secretString("{\"secret\": \"v1\"}"));
        assertThat(store.getPrevious("rotated")).isEmpty();
        client.putSecretValue(request -> request.secretId("rotated").secretString("{\"secret\": \"v2\"}"));

        assertThat(store.getCurrent("rotated")).hasValueSatisfying(current -> {
            assertThat(current.payload()).isEqualTo("{\"secret\": \"v2\"}");
            assertThat(current.createdAt()).isBetween(
                    Instant.now().minus(Duration.ofMinutes(5)), Instant.now().plus(Duration.ofMinutes(5)));
        });
        assertThat(store.getPrevious("rotated")).hasValueSatisfying(
                previous -> assertThat(previous.payload()).isEqualTo("{\"secret\": \"v1\"}"));
    }

    @Test
    void letsAnExecutorRecoverFromARotation() {
        client.createSecret(request -> request.name("recovered").secretString("{\"secret\": \"v1\"}"));
        SecretExecutor<SimpleSecret> executor = SecretService.builder()
                .propertySource(name -> "aws:recovered")
                .store(new AwsSecretsManagerStore(client))
                .externalReferencePrefix("aws:")
                .build()
                .executorBuilderFor("any", SimpleSecret.class)
                .withAutoUpdateOn(IllegalSecretException.class)
                .build();
        assertThat(useAccepting("v1", executor)).isEqualTo("v1");

        client.putSecretValue(request -> request.secretId("recovered").secretString("{\"secret\": \"v2\"}"));

        assertThat(useAccepting("v2", executor)).isEqualTo("v2");
        assertThat(useAccepting("v1", executor)).isEqualTo("v1");
        assertThatThrownBy(() -> useAccepting("v3", executor)).isInstanceOf(IllegalSecretException.class);
    }

    private static String useAccepting(String accepted, SecretExecutor<SimpleSecret> executor) {
        return executor.run(secret -> {
            if (!secret.getSecret().equals(accepted)) {
                throw new IllegalSecretException("rejected");
            }
            return secret.getSecret();
        });
    }
}
