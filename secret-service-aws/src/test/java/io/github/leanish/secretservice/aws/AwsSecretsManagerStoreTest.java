/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import io.github.leanish.secretservice.InvalidSecretFormatException;
import io.github.leanish.secretservice.SecretExecutor;
import io.github.leanish.secretservice.SecretService;
import io.github.leanish.secretservice.SimpleSecret;
import io.github.leanish.secretservice.StoredSecret;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueResponse;
import software.amazon.awssdk.services.secretsmanager.model.ResourceNotFoundException;
import software.amazon.awssdk.services.secretsmanager.model.SecretsManagerException;

class AwsSecretsManagerStoreTest {

    private static final String ARN = "arn:aws:secretsmanager:eu-north-1:111122223333:secret:orders-AbCdEf";
    private static final Instant CREATED = Instant.parse("2026-05-04T03:02:01Z");

    @Test
    void readsEachStageByNameWithoutAVersionId() {
        FakeClient client = new FakeClient(() -> response("{\"secret\": \"a\"}"));
        AwsSecretsManagerStore store = new AwsSecretsManagerStore(client);

        assertThat(store.getCurrent("orders")).contains(new StoredSecret("{\"secret\": \"a\"}", CREATED));
        assertThat(store.getPrevious(ARN)).contains(new StoredSecret("{\"secret\": \"a\"}", CREATED));

        assertThat(client.requests).containsExactly(
                GetSecretValueRequest.builder().secretId("orders").versionStage("AWSCURRENT").build(),
                GetSecretValueRequest.builder().secretId(ARN).versionStage("AWSPREVIOUS").build());
    }

    @Test
    void reportsAMissingSecretAsAbsent() {
        AwsSecretsManagerStore store = new AwsSecretsManagerStore(new FakeClient(() -> {
            throw ResourceNotFoundException.builder().message("not there").build();
        }));

        assertThat(store.getCurrent("orders")).isEmpty();
        assertThat(store.getPrevious("orders")).isEmpty();
    }

    @Test
    void passesOtherFailuresOn() {
        SecretsManagerException denied = (SecretsManagerException) SecretsManagerException.builder()
                .message("denied").statusCode(403).build();
        AwsSecretsManagerStore store = new AwsSecretsManagerStore(new FakeClient(() -> {
            throw denied;
        }));

        assertThatThrownBy(() -> store.getCurrent("orders")).isSameAs(denied);
    }

    @Test
    void refusesABinarySecret() {
        AwsSecretsManagerStore store = new AwsSecretsManagerStore(new FakeClient(() -> GetSecretValueResponse
                .builder().secretBinary(SdkBytes.fromUtf8String("bytes")).createdDate(CREATED).build()));

        assertThatThrownBy(() -> store.getCurrent("orders"))
                .isInstanceOf(InvalidSecretFormatException.class)
                .hasMessageContaining("orders");
    }

    @Test
    void servesAnExecutorUnderTheNameItWasAskedFor() {
        FakeClient client = new FakeClient(() -> response("{\"secret\": \"a\"}"));
        SecretService service = SecretService.builder().propertySource(name -> "aws:" + ARN)
                .store(new AwsSecretsManagerStore(client)).externalReferencePrefix("aws:").build();
        SecretExecutor<SimpleSecret> executor = service.executorBuilderFor("any", SimpleSecret.class).build();

        assertThat(executor.<String, RuntimeException>run(SimpleSecret::getSecret)).isEqualTo("a");
        assertThat(service.updateLatest(ARN)).isEqualTo(1);
        assertThat(service.updateLatest("name-in-the-response")).isZero();
    }

    @Test
    void closesOnlyAClientItMadeAndOnlyOnce() {
        FakeClient callers = new FakeClient(() -> response("{}"));
        FakeClient own = new FakeClient(() -> response("{}"));
        AwsSecretsManagerStore store = new AwsSecretsManagerStore(own, true);

        new AwsSecretsManagerStore(callers).close();
        store.close();
        store.close();

        assertThat(callers.closed).isZero();
        assertThat(own.closed).isEqualTo(1);
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void makesAClientFromTheSdksDefaults() {
        Map<String, String> defaults = Map.of("aws.region", "eu-north-1", "aws.accessKeyId", "test",
                "aws.secretAccessKey", "test", "aws.endpointUrlSecretsManager", "http://localhost:1");
        defaults.forEach(System::setProperty);
        try (SecretsManagerClient client = AwsSecretsManagerStore.defaultClient()) {
            assertThat(client.serviceClientConfiguration().region()).isEqualTo(Region.EU_NORTH_1);
            assertThat(client.serviceClientConfiguration().overrideConfiguration().apiCallTimeout())
                    .contains(Duration.ofSeconds(10));

            AwsSecretsManagerStore store = AwsSecretsManagerStore.create();
            store.close();
            store.close();
        } finally {
            defaults.keySet().forEach(System::clearProperty);
        }
    }

    @Test
    void rejectsNulls() {
        AwsSecretsManagerStore store = new AwsSecretsManagerStore(new FakeClient(() -> response("{}")));

        assertThatNullPointerException().isThrownBy(() -> new AwsSecretsManagerStore(null));
        assertThatNullPointerException().isThrownBy(() -> store.getCurrent(null));
    }

    private static GetSecretValueResponse response(String secret) {
        return GetSecretValueResponse.builder().secretString(secret).createdDate(CREATED)
                .name("name-in-the-response").arn(ARN).versionId("some-version").build();
    }

    private static final class FakeClient implements SecretsManagerClient {

        private final Supplier<GetSecretValueResponse> answer;
        private final List<GetSecretValueRequest> requests = new ArrayList<>();
        private int closed;

        FakeClient(Supplier<GetSecretValueResponse> answer) {
            this.answer = answer;
        }

        @Override
        public GetSecretValueResponse getSecretValue(GetSecretValueRequest request) {
            requests.add(request);
            return answer.get();
        }

        @Override
        public String serviceName() {
            return SERVICE_NAME;
        }

        @Override
        public void close() {
            closed++;
        }
    }
}
