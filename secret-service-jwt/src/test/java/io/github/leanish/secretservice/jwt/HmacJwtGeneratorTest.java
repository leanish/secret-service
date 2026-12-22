/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.Provider;
import java.security.ProviderException;
import java.security.Security;
import java.security.spec.AlgorithmParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.MacSpi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import io.github.leanish.secretservice.JwtSecret;
import io.github.leanish.secretservice.RedactedException;
import io.github.leanish.secretservice.SecretService;
import io.github.leanish.secretservice.jwt.HmacJwtGenerator.Options;
import io.github.leanish.secretservice.testkit.InMemorySecretStore;
import io.github.leanish.secretservice.testkit.TestSecretService;

class HmacJwtGeneratorTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00.987Z");
    private static final Options FIXED_TIME = Options.defaults().withClock(Clock.fixed(NOW, ZoneOffset.UTC));
    private static final Map<Target, String> PROPERTIES = Map.of(
            Target.ORDERS, "orders.jwt", Target.BILLING, "billing.jwt", Target.SEARCH, "search.jwt");

    private final SecretService secrets = TestSecretService.ofProperties(Map.of(
            "orders.jwt", new JwtSecret(key(Target.ORDERS)),
            "billing.jwt", new JwtSecret(key(Target.BILLING)),
            "search.jwt", new JwtSecret(key(Target.SEARCH))));

    @ParameterizedTest
    @EnumSource
    void signsWithTheTargetsOwnSecret(Target target) throws Exception {
        String token = new HmacJwtGenerator<>(secrets, PROPERTIES, FIXED_TIME).generate("web", target);

        for (Target other : Target.values()) {
            assertThat(isSignedWith(token, key(other))).isEqualTo(other == target);
        }
    }

    @Test
    void datesATokenWithTheClocksSecond() throws Exception {
        SignedJWT token = SignedJWT.parse(
                new HmacJwtGenerator<>(secrets, PROPERTIES, FIXED_TIME).generate("web \"one\"", Target.ORDERS));

        assertThat(token.getHeader().toJSONObject()).isEqualTo(Map.of("alg", "HS512"));
        JWTClaimsSet claims = token.getJWTClaimsSet();
        assertThat(claims.getClaims()).containsOnlyKeys("sub", "iat", "exp");
        assertThat(claims.getSubject()).isEqualTo("web \"one\"");
        assertThat(claims.getIssueTime()).isEqualTo(Date.from(Instant.parse("2026-06-01T12:00:00Z")));
        assertThat(claims.getExpirationTime()).isEqualTo(Date.from(Instant.parse("2026-06-01T12:05:00Z")));
    }

    @Test
    void addsWhatIsConfigured() throws Exception {
        Options options = FIXED_TIME.withTimeToLive(Duration.ofSeconds(30)).withIssuer("gateway")
                .withAudience("orders");

        JWTClaimsSet claims = SignedJWT.parse(
                new HmacJwtGenerator<>(secrets, PROPERTIES, options).generate("web", Target.ORDERS)).getJWTClaimsSet();

        assertThat(claims.getIssuer()).isEqualTo("gateway");
        assertThat(claims.getAudience()).isEqualTo(List.of("orders"));
        assertThat(claims.getExpirationTime()).isEqualTo(Date.from(Instant.parse("2026-06-01T12:00:30Z")));
    }

    @Test
    void usesTheCurrentTimeByDefault() throws Exception {
        String token = new HmacJwtGenerator<>(secrets, PROPERTIES).generate("web", Target.ORDERS);

        assertThat(SignedJWT.parse(token).getJWTClaimsSet().getIssueTime()).isCloseTo(new Date(), 10_000);
    }

    @Test
    void readsTheSecretOnEachCall() throws Exception {
        InMemorySecretStore store = new InMemorySecretStore();
        SecretService service = SecretService.builder().propertySource(name -> "stored:orders_jwt")
                .store(store).externalReferencePrefix("stored:").build();
        HmacJwtGenerator<String> generator = new HmacJwtGenerator<>(service, Map.of("orders", "orders.jwt"));
        store.put("orders_jwt", "{\"JWT_SECRET\": \"" + key(Target.ORDERS) + "\"}");
        assertThat(isSignedWith(generator.generate("web", "orders"), key(Target.ORDERS))).isTrue();

        store.rotate("orders_jwt", "{\"JWT_SECRET\": \"" + key(Target.BILLING) + "\"}");
        service.updateLatest("orders_jwt");

        assertThat(isSignedWith(generator.generate("web", "orders"), key(Target.BILLING))).isTrue();
    }

    @Test
    void failsWhenBuiltWithoutAProperty() {
        assertThatIllegalStateException()
                .isThrownBy(() -> new HmacJwtGenerator<>(secrets, Map.of(Target.ORDERS, "missing.jwt")))
                .withMessageContaining("missing.jwt");
    }

    @Test
    void refusesKeysShorterThanTheMinimum() {
        String accented = "é".repeat(32);

        assertThat(generatorWithKey("k".repeat(64), Options.defaults()).generate("web", "orders")).isNotBlank();
        assertThat(generatorWithKey(accented, Options.defaults()).generate("web", "orders")).isNotBlank();
        HmacJwtGenerator<String> tooShort = generatorWithKey("k".repeat(63), Options.defaults());
        assertThatIllegalStateException().isThrownBy(() -> tooShort.generate("web", "orders"))
                .withMessageContaining("orders.jwt")
                .withMessageNotContaining("kk");
    }

    @Test
    void acceptsAnyKeyThatIsNotBlankWithoutAMinimum() {
        Options anyLength = Options.defaults().withMinKeyBytes(0);

        assertThat(generatorWithKey("k", anyLength).generate("web", "orders")).isNotBlank();
        HmacJwtGenerator<String> blank = generatorWithKey("  ", anyLength);
        assertThatIllegalStateException().isThrownBy(() -> blank.generate("web", "orders"))
                .withMessageContaining("orders.jwt");
    }

    @Test
    void hidesWhatACryptographyProviderSaysWhenItFails() {
        HmacJwtGenerator<Target> generator = new HmacJwtGenerator<>(secrets, PROPERTIES);
        Provider failing = new FailingProvider();
        Security.insertProviderAt(failing, 1);
        try {
            assertThatIllegalStateException().isThrownBy(() -> generator.generate("web", Target.ORDERS))
                    .withMessageContaining("orders.jwt")
                    .havingCause()
                    .isInstanceOf(RedactedException.class)
                    .withMessage(ProviderException.class.getName())
                    .withNoCause();
        } finally {
            Security.removeProvider(failing.getName());
        }
    }

    @Test
    void readsNoPropertyWhenOneOfTheTargetsHasNone() {
        List<String> read = new ArrayList<>();
        SecretService service = SecretService.builder().propertySource(name -> {
            read.add(name);
            return "{\"JWT_SECRET\": \"any\"}";
        }).build();
        Map<String, String> properties = new HashMap<>();
        properties.put("orders", "orders.jwt");
        properties.put("billing", null);

        assertThatNullPointerException().isThrownBy(() -> new HmacJwtGenerator<>(service, properties));

        assertThat(read).isEmpty();
    }

    @Test
    void refusesArgumentsItCannotUse() {
        HmacJwtGenerator<Object> generator = new HmacJwtGenerator<>(secrets, Map.of("orders", "orders.jwt"));

        assertThatNullPointerException().isThrownBy(() -> generator.generate(null, "orders"));
        assertThatNullPointerException().isThrownBy(() -> generator.generate("web", null));
        assertThatIllegalArgumentException().isThrownBy(() -> generator.generate("web", "a-private-key"))
                .withMessageNotContaining("a-private-key");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT-1S", "PT1.5S", "PT0.999S"})
    void refusesATimeToLiveThatIsNotWholeSeconds(String timeToLive) {
        Options options = Options.defaults();

        assertThatIllegalArgumentException().isThrownBy(() -> options.withTimeToLive(Duration.parse(timeToLive)));
    }

    @Test
    void refusesOptionsThatMakeNoSense() {
        Options options = Options.defaults();
        HmacJwtGenerator<Target> endless = new HmacJwtGenerator<>(
                secrets, PROPERTIES, options.withTimeToLive(Duration.ofSeconds(Long.MAX_VALUE)));

        assertThatIllegalArgumentException().isThrownBy(() -> endless.generate("web", Target.ORDERS));
        assertThatIllegalArgumentException().isThrownBy(() -> options.withMinKeyBytes(-1));
        assertThatNullPointerException().isThrownBy(() -> options.withClock(null));
    }

    private static HmacJwtGenerator<String> generatorWithKey(String key, Options options) {
        return new HmacJwtGenerator<>(
                TestSecretService.ofValue(new JwtSecret(key)), Map.of("orders", "orders.jwt"), options);
    }

    private static boolean isSignedWith(String token, String key) throws Exception {
        return SignedJWT.parse(token).verify(new MACVerifier(key.getBytes(StandardCharsets.UTF_8)));
    }

    private static String key(Target target) {
        return (target.name() + "-key-ñ").repeat(8);
    }

    private enum Target { ORDERS, BILLING, SEARCH }

    private static final class FailingProvider extends Provider {

        private static final long serialVersionUID = 1L;

        FailingProvider() {
            super("Failing", "1", "Fails to sign");
            put("Mac.HmacSHA512", FailingMac.class.getName());
        }
    }

    /** Fails when it signs, as a hardware module without a connection may do. A failure to start would try the JDK's own. */
    public static final class FailingMac extends MacSpi {

        private String key = "";

        @Override
        protected int engineGetMacLength() {
            return 64;
        }

        @Override
        protected void engineInit(Key key, AlgorithmParameterSpec parameters) {
            this.key = new String(key.getEncoded(), StandardCharsets.UTF_8);
        }

        @Override
        protected void engineUpdate(byte input) { }

        @Override
        protected void engineUpdate(byte[] input, int offset, int length) { }

        @Override
        protected byte[] engineDoFinal() {
            throw new ProviderException("can't sign with " + key);
        }

        @Override
        protected void engineReset() { }
    }
}
