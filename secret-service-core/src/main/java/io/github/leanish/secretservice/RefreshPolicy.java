/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.time.Duration;

import org.jspecify.annotations.Nullable;

import lombok.With;

/**
 * When an executor refreshes by time.
 *
 * @param interval how long a version is used after it was read; null when it isn't refreshed by time
 * @param ahead whether to read again a little before the interval passes, at a random moment
 * @param maxAgeIfError how long after it was read a version can be used while the refresh fails; without effect when it isn't
 *        longer than the interval
 */
@With
record RefreshPolicy(@Nullable Duration interval, boolean ahead, Duration maxAgeIfError) { }
