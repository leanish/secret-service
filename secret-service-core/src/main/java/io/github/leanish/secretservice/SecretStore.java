/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Optional;

/**
 * Reads secrets from a backend. Implementations are safe for concurrent use, report a missing secret or version as empty
 * and any other failure as an unchecked exception, and never put a payload in an exception.
 *
 * <p>Reads of the same secret and version at the same time share one call. So an implementation that gets its own
 * credentials from a secret must not need the one it is being asked for: it would wait for itself forever.
 */
public interface SecretStore {

    /** The active version of the secret. */
    Optional<StoredSecret> getCurrent(String secretName);

    /** The version that was active before the last rotation. */
    Optional<StoredSecret> getPrevious(String secretName);
}
