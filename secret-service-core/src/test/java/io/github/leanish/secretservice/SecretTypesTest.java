/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SecretTypesTest {

    private static final String VALUE = "Zq7-sentinel-Xw9";

    @Test
    void readsEachTypeFromItsKeys() {
        assertThat(read("{\"secret\": \"" + VALUE + "\"}", SimpleSecret.class).getSecret()).isEqualTo(VALUE);
        assertThat(read("{\"JWT_SECRET\": \"" + VALUE + "\"}", JwtSecret.class).getSecret()).isEqualTo(VALUE);
        CredentialsSecret credentials =
                read("{\"username\": \"ada\", \"password\": \"" + VALUE + "\"}", CredentialsSecret.class);
        assertThat(credentials.getUsername()).isEqualTo("ada");
        assertThat(credentials.getPassword()).isEqualTo(VALUE);
    }

    @Test
    void ignoresKeysATypeDoesNotHave() {
        assertThat(read("{\"secret\": \"" + VALUE + "\", \"rotated\": {\"by\": 7}}", SimpleSecret.class))
                .isEqualTo(new SimpleSecret(VALUE));
        assertThat(read("{\"api_key\": \"" + VALUE + "\", \"other\": 1}", ApiKey.class).apiKey()).isEqualTo(VALUE);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "SimpleSecret      | secret",
            "JwtSecret         | JWT_SECRET",
            "CredentialsSecret | username",
            "CredentialsSecret | password",
            "Map               | secret"})
    void acceptsOnlyAStringForAKey(String typeName, String key) {
        Class<?> type = List.of(SimpleSecret.class, JwtSecret.class, CredentialsSecret.class, Map.class).stream()
                .filter(candidate -> candidate.getSimpleName().equals(typeName)).findFirst().orElseThrow();

        for (String json : List.of("null", "7", "true", "[\"x\"]", "{\"x\": \"y\"}")) {
            assertInvalid("{\"username\": \"x\", \"password\": \"x\", \"secret\": \"x\", \"JWT_SECRET\": \"x\"}"
                    .replace("\"" + key + "\": \"x\"", "\"" + key + "\": " + json), type);
        }
        if (type != Map.class) {
            assertInvalid("{\"other\": \"x\"}", type);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "null", "\"Zq7-sentinel-Xw9\"", "[]", "", "not JSON: Zq7-sentinel-Xw9",
            "{\"secret\": \"a\", \"secret\": \"Zq7-sentinel-Xw9\"}",
            "{\"secret\": \"a\", \"other\": {\"b\": 1, \"b\": 2}}",
            "{\"secret\": \"Zq7-sentinel-Xw9\"} trailing",
            "{\"secret\": \"Zq7-sentinel-Xw9\"",
            "{\"Secret\": \"Zq7-sentinel-Xw9\"}"})
    void refusesAnythingButOneObject(String payload) {
        assertInvalid(payload, SimpleSecret.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "\"x\"", "{\"api_key\": \"a\", \"api_key\": \"b\"}", "{\"api_key\": \"a\"} {}"})
    void refusesAnythingButOneObjectForACustomTypeToo(String payload) {
        assertInvalid(payload, ApiKey.class);
    }

    @Test
    void saysNothingAboutAPayloadItCannotRead() {
        assertInvalid("{\"api_key\": \"" + VALUE + "\"}", FailingType.class);
        assertInvalid("{\"api_key\": {\"" + VALUE + "\": 1}}", ApiKey.class);
    }

    @Test
    void givesAMapThatMasksItsValuesAndCannotChange() {
        Map<String, String> secret = service("{\"host\": \"" + VALUE + "\"}").executorBuilderFor("any").build()
                .run(map -> map);

        assertThat(secret).isEqualTo(Map.of("host", VALUE)).hasToString("{host=...}");
        assertThat(secret.get("host")).isEqualTo(VALUE);
        assertThat(secret.get("port")).isNull();
        assertThat(secret.get(null)).isNull();
        assertThat(secret.containsKey("host")).isTrue();
        assertThat(secret.containsKey("port")).isFalse();
        assertThat(secret.containsKey(null)).isFalse();
        assertThatThrownBy(() -> secret.put("host", "x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> secret.entrySet().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(read("{\"host\": \"" + VALUE + "\"}", Map.class)).hasToString("{host=...}");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            " not JSON\n", "{\"b\": {\"c\": 1}, \"a\": 1, \"a\":  2}\n", "Zq7-sentinel-Xw9"})
    void passesARawSecretOnAsItIs(String payload) {
        RawSecret inline = read(payload, RawSecret.class);
        Scenario scenario = new Scenario();
        scenario.store().put(Scenario.SECRET, payload);
        RawSecret stored = scenario.serviceBuilder().build()
                .executorBuilderFor("any", RawSecret.class).build().run(secret -> secret);

        assertThat(List.of(inline, stored)).allSatisfy(secret -> {
            assertThat(secret.value()).isEqualTo(payload);
            assertThat(secret).hasToString("RawSecret{value=...}");
        });
    }

    static List<Object> maskedSecrets() {
        return List.of(new SimpleSecret(VALUE), new JwtSecret(VALUE), new CredentialsSecret(VALUE, VALUE),
                new RawSecret(VALUE), new StoredSecret(VALUE, Instant.EPOCH));
    }

    @ParameterizedTest
    @MethodSource("maskedSecrets")
    void showsNoPartOfAValue(Object secret) {
        assertThat(secret.toString()).contains("=...").doesNotContain("Zq7", "sentinel", "Xw9");
    }

    @Test
    void masksAnything() {
        assertThat(SecretMask.mask(null)).isEqualTo("<null>");
        assertThat(SecretMask.mask("")).isEqualTo("...");
        assertThat(SecretMask.mask(VALUE)).isEqualTo("...");
    }

    @Test
    void comparesByValue() {
        assertThat(new SimpleSecret("a")).isEqualTo(new SimpleSecret("a")).hasSameHashCodeAs(new SimpleSecret("a"))
                .isNotEqualTo(new SimpleSecret("b")).isNotEqualTo(new JwtSecret("a"));
        assertThat(new JwtSecret("a")).isEqualTo(new JwtSecret("a")).isNotEqualTo(new JwtSecret("b"));
        assertThat(new CredentialsSecret("a", "b")).isEqualTo(new CredentialsSecret("a", "b"))
                .hasSameHashCodeAs(new CredentialsSecret("a", "b"))
                .isNotEqualTo(new CredentialsSecret("a", "c")).isNotEqualTo(new CredentialsSecret("c", "b"));
    }

    @Test
    void holdsNoNulls() {
        assertThatNullPointerException().isThrownBy(() -> new SimpleSecret(null));
        assertThatNullPointerException().isThrownBy(() -> new JwtSecret(null));
        assertThatNullPointerException().isThrownBy(() -> new CredentialsSecret(null, "b"));
        assertThatNullPointerException().isThrownBy(() -> new CredentialsSecret("a", null));
        assertThatNullPointerException().isThrownBy(() -> new RawSecret(null));
        assertThatNullPointerException().isThrownBy(() -> new StoredSecret(null, Instant.EPOCH));
        assertThatNullPointerException().isThrownBy(() -> new StoredSecret("a", null));
        assertThatNullPointerException().isThrownBy(() -> new SecretVersionInfo(null, Instant.EPOCH));
        assertThatNullPointerException().isThrownBy(() -> new SecretVersionInfo("a", null));
    }

    private static void assertInvalid(String payload, Class<?> type) {
        assertThatThrownBy(() -> read(payload, type)).isInstanceOf(InvalidSecretFormatException.class)
                .satisfies(thrown -> {
                    StringWriter printed = new StringWriter();
                    thrown.printStackTrace(new PrintWriter(printed));
                    assertThat(printed.toString()).contains("the.property").doesNotContain("Zq7", "sentinel", "Xw9");
                });
    }

    private static <T> T read(String payload, Class<T> type) {
        return service(payload).executorBuilderFor("the.property", type).build().run(secret -> secret);
    }

    private static SecretService service(String payload) {
        return SecretService.builder().propertySource(name -> payload).build();
    }

    record ApiKey(String apiKey) { }

    record FailingType(String apiKey) {

        FailingType {
            throw new IllegalArgumentException("Bad key: " + apiKey);
        }
    }
}
