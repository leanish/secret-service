/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

/** Where external references lead: what they start with and how the store behind them is read. */
record ExternalSecrets(String referencePrefix, StoreFetcher fetcher) { }
