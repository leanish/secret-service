/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Map;
import java.util.Map.Entry;
import java.util.function.Function;
import java.util.stream.Collectors;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Reads payloads as one secret type. */
final class SecretParser<T> {

    private static final JsonMapper MAPPER = JsonMapper
            .builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** The built-in types, whose fields have to be JSON strings: Jackson's own binding would convert numbers. */
    private static final Map<Class<?>, Function<String, ?>> BUILT_IN = Map.of(
            RawSecret.class, RawSecret::new,
            Map.class, payload -> stringMap(object(payload)),
            SimpleSecret.class, payload -> new SimpleSecret(text(object(payload), "secret")),
            JwtSecret.class, payload -> new JwtSecret(text(object(payload), "JWT_SECRET")),
            CredentialsSecret.class, payload -> {
                ObjectNode object = object(payload);
                return new CredentialsSecret(text(object, "username"), text(object, "password"));
            });

    private final Function<String, T> parsing;

    private SecretParser(Function<String, T> parsing) {
        this.parsing = parsing;
    }

    @SuppressWarnings("unchecked") // each built-in type is mapped to a function that returns it
    static <T> SecretParser<T> of(Class<T> type) {
        Function<String, ?> builtIn = BUILT_IN.get(type);
        return builtIn == null
                ? new SecretParser<>(payload -> bind(object(payload), type))
                : new SecretParser<>((Function<String, T>) builtIn);
    }

    static SecretParser<Map<String, String>> ofStringMap() {
        return new SecretParser<>(payload -> stringMap(object(payload)));
    }

    /**
     * Reads a payload.
     *
     * @param name the secret's name, or the property's for an inline value
     */
    T parse(String name, String payload) {
        try {
            return parsing.apply(payload);
        } catch (RuntimeException e) {
            throw new InvalidSecretFormatException(name, RedactedException.of(e));
        }
    }

    private static ObjectNode object(String payload) {
        if (MAPPER.readTree(payload) instanceof ObjectNode object) {
            return object;
        }
        throw new IllegalArgumentException("Not a JSON object");
    }

    private static <T> T bind(ObjectNode object, Class<T> type) {
        T value = MAPPER.treeToValue(object, type);
        if (value == null) {
            throw new IllegalArgumentException("Bound to null");
        }
        return value;
    }

    private static Map<String, String> stringMap(ObjectNode object) {
        return new MaskedMap(object.properties().stream()
                .collect(Collectors.toUnmodifiableMap(Entry::getKey, entry -> text(entry.getValue()))));
    }

    private static String text(ObjectNode object, String key) {
        return text(object.path(key));
    }

    private static String text(JsonNode node) {
        if (!node.isString()) {
            throw new IllegalArgumentException("Not a JSON string");
        }
        return node.stringValue();
    }
}
