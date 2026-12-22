/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;

class ExceptionsTest {

    private static final String SECRET = "Zq7-sentinel-Xw9";

    @Test
    void redactsEverythingButTheClassAndTheStackTrace() {
        IllegalStateException original =
                new IllegalStateException(SECRET, new IllegalArgumentException(SECRET));
        original.addSuppressed(new IllegalArgumentException(SECRET));

        assertThat(RedactedException.of(original))
                .hasMessage("java.lang.IllegalStateException")
                .hasNoCause()
                .hasNoSuppressedExceptions()
                .satisfies(redacted -> assertThat(redacted.getStackTrace()).isEqualTo(original.getStackTrace()));
    }

    @Test
    void redactsAnExceptionThatFailsToGiveItsStackTrace() {
        IllegalStateException original = new IllegalStateException(SECRET) {
            private static final long serialVersionUID = 1L;

            @Override
            public StackTraceElement[] getStackTrace() {
                throw new IllegalStateException(SECRET);
            }
        };

        assertThat(RedactedException.of(original)).hasMessage(original.getClass().getName()).hasNoCause()
                .hasNoSuppressedExceptions();
    }

    @Test
    void redactsTheCauseOfARejection() {
        Throwable cause = new IllegalStateException(SECRET);

        assertThat(new IllegalSecretException(cause)).hasMessageNotContaining(SECRET)
                .cause().isInstanceOf(RedactedException.class);
        assertThat(new IllegalSecretException("rejected", cause)).hasMessage("rejected")
                .cause().isInstanceOf(RedactedException.class);
        assertThat(new IllegalSecretException("rejected")).hasMessage("rejected").hasNoCause();
        assertThat(new IllegalSecretException()).hasMessage(null).hasNoCause();
    }

    @Test
    void letsStoresReportTheirProblems() {
        assertThat(new InvalidSecretFormatException("orders")).hasMessageContaining("orders").hasNoCause();
        assertThat(new SecretStoreException("no answer")).hasMessage("no answer");
        assertThatNullPointerException().isThrownBy(() -> new SecretStoreException(null));
    }
}
