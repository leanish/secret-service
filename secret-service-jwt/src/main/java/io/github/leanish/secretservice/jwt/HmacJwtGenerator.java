/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.jwt;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.ProviderException;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import io.github.leanish.secretservice.JwtSecret;
import io.github.leanish.secretservice.RedactedException;
import io.github.leanish.secretservice.SecretExecutor;
import io.github.leanish.secretservice.SecretService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Issues short-lived tokens for calling other services, each signed with the secret shared with that service. A token is
 * a compact JWS with algorithm HS512 and the claims {@code iat}, {@code exp}, {@code sub} and, when configured,
 * {@code iss} and {@code aud}. The key is the UTF-8 encoding of the {@link JwtSecret}. Safe for concurrent use.
 *
 * @param <K> what identifies a target service
 */
public final class HmacJwtGenerator<K> {

    private static final String ALGORITHM = "HmacSHA512";
    private static final String HEADER = base64Url("{\"alg\":\"HS512\"}".getBytes(StandardCharsets.UTF_8));
    private static final JsonMapper JSON = new JsonMapper();

    private final Map<K, Signer> signers;
    private final Options options;

    /** A generator with the default {@link Options}. */
    public HmacJwtGenerator(SecretService secretService, Map<K, String> propertyNameByKey) {
        this(secretService, propertyNameByKey, Options.defaults());
    }

    /**
     * Builds one executor per target service, without reading any stored secret yet.
     *
     * @param propertyNameByKey the property that holds each target's {@link JwtSecret} or a reference to it
     * @throws IllegalStateException when a property has no value
     */
    public HmacJwtGenerator(SecretService secretService, Map<K, String> propertyNameByKey, Options options) {
        Objects.requireNonNull(secretService, "secretService");
        this.options = Objects.requireNonNull(options, "options");
        this.signers = Map.copyOf(propertyNameByKey).entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Entry::getKey, entry -> new Signer(entry.getValue(),
                        secretService.executorBuilderFor(entry.getValue(), JwtSecret.class).build())));
    }

    /**
     * Signs a new token. Tokens aren't cached.
     *
     * @throws IllegalArgumentException when no property was given for the key, or the time to live is so long that the
     *         expiration can't be written
     * @throws IllegalStateException when the target's secret is blank or shorter than the minimum
     */
    public String generate(String subject, K key) {
        Objects.requireNonNull(subject, "subject");
        Signer signer = signers.get(Objects.requireNonNull(key, "key"));
        if (signer == null) {
            throw new IllegalArgumentException("No property was given for this key");
        }
        String unsigned = HEADER + "." + base64Url(JSON.writeValueAsBytes(claims(subject)));
        return signer.executor.run(secret -> unsigned + "." + base64Url(sign(unsigned, secret, signer.propertyName)));
    }

    private Map<String, Object> claims(String subject) {
        long issuedAt = options.clock.instant().getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        options.issuer.ifPresent(issuer -> claims.put("iss", issuer));
        claims.put("sub", subject);
        options.audience.ifPresent(audience -> claims.put("aud", audience));
        claims.put("iat", issuedAt);
        claims.put("exp", expiration(issuedAt));
        return claims;
    }

    private long expiration(long issuedAt) {
        try {
            return Math.addExact(issuedAt, options.timeToLive.toSeconds());
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("The time to live is too long: " + options.timeToLive, e);
        }
    }

    private byte[] sign(String unsigned, JwtSecret secret, String propertyName) {
        byte[] key = secret.getSecret().getBytes(StandardCharsets.UTF_8);
        if (secret.getSecret().isBlank() || key.length < options.minKeyBytes) {
            throw new IllegalStateException(
                    "The signing key is blank or too short, the minimum is " + options.minKeyBytes + " bytes: " + propertyName);
        }
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
            return mac.doFinal(unsigned.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException | ProviderException e) {
            throw new IllegalStateException("Can't sign with the key of: " + propertyName, RedactedException.of(e));
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private record Signer(String propertyName, SecretExecutor<JwtSecret> executor) { }

    /** What a generator's tokens have in common. Immutable: each {@code with...} call returns new options. */
    public static final class Options {

        private static final Options DEFAULTS = new Options(
                Duration.ofMinutes(5), Optional.empty(), Optional.empty(), Clock.systemUTC(), 64);

        private final Duration timeToLive;
        private final Optional<String> issuer;
        private final Optional<String> audience;
        private final Clock clock;
        private final int minKeyBytes;

        private Options(
                Duration timeToLive, Optional<String> issuer, Optional<String> audience, Clock clock, int minKeyBytes) {
            this.timeToLive = timeToLive;
            this.issuer = issuer;
            this.audience = audience;
            this.clock = clock;
            this.minKeyBytes = minKeyBytes;
        }

        /** Tokens that last 5 minutes, without issuer or audience, signed with keys of at least 64 bytes. */
        public static Options defaults() {
            return DEFAULTS;
        }

        /**
         * How long a token lasts.
         *
         * @throws IllegalArgumentException when it isn't a positive number of whole seconds
         */
        public Options withTimeToLive(Duration timeToLive) {
            if (!timeToLive.isPositive() || !timeToLive.equals(timeToLive.truncatedTo(ChronoUnit.SECONDS))) {
                throw new IllegalArgumentException(
                        "The time to live isn't a positive number of whole seconds: " + timeToLive);
            }
            return new Options(timeToLive, issuer, audience, clock, minKeyBytes);
        }

        /** The {@code iss} claim. */
        public Options withIssuer(String issuer) {
            return new Options(timeToLive, Optional.of(Objects.requireNonNull(issuer, "issuer")), audience, clock, minKeyBytes);
        }

        /** The {@code aud} claim. */
        public Options withAudience(String audience) {
            return new Options(timeToLive, issuer, Optional.of(Objects.requireNonNull(audience, "audience")), clock, minKeyBytes);
        }

        /** What tokens are dated with. The system's UTC clock by default. */
        public Options withClock(Clock clock) {
            return new Options(timeToLive, issuer, audience, Objects.requireNonNull(clock, "clock"), minKeyBytes);
        }

        /**
         * The shortest key accepted, in UTF-8 bytes; 0 accepts any that isn't blank. RFC 7518 requires 64 for HS512:
         * whoever has a token signed with a short key can guess the key offline. Lower it only for keys already in use.
         *
         * @throws IllegalArgumentException when it is negative
         */
        public Options withMinKeyBytes(int minKeyBytes) {
            if (minKeyBytes < 0) {
                throw new IllegalArgumentException("The minimum key length is negative: " + minKeyBytes);
            }
            return new Options(timeToLive, issuer, audience, clock, minKeyBytes);
        }
    }
}
