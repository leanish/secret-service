/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Optional;

/**
 * Holds the version of a secret that an executor works with, and changes it when it's refreshed. It knows nothing about
 * actions or rejections.
 *
 * <p>Every change makes a new {@link Slot}, so holding a version again is another slot. Whoever wants to replace what it saw
 * can tell that way, under the lock, whether anything changed meanwhile.
 */
final class SecretCache<T> {

    private final SecretSource<T> source;
    private final RefreshTimer timer;
    private final UpdateNotifier<T> notifier;
    private final LifecycleEvents events;
    private final ExecutorLock lock;
    private volatile Slot<T> slot = new Slot<>(Optional.empty());

    SecretCache(
            SecretSource<T> source,
            RefreshTimer timer,
            UpdateNotifier<T> notifier,
            LifecycleEvents events,
            ExecutorLock lock) {
        this.source = source;
        this.timer = timer;
        this.notifier = notifier;
        this.events = events;
        this.lock = lock;
    }

    /** What it holds now, which may be nothing. It never reads the store. */
    Slot<T> slot() {
        return slot;
    }

    /** The held version, after reading it if there is none or a refresh is due. If a due refresh fails, it keeps the old one. */
    SecretVersion<T> get() {
        if (slot.isEmpty()) {
            return lock.locked(() -> slot.version().map(this::use).orElseGet(this::refresh));
        }
        if (timer.isDue()) {
            lock.locked(this::refreshIfDue);
        }
        return use(slot.version().orElseThrow());
    }

    /** Reads the current version and holds it from now on, unless it is the one already held. */
    SecretVersion<T> refresh() {
        return lock.locked(() -> {
            SecretVersion<T> current = source.current();
            if (slot.version().filter(current::isSameAs).isPresent()) {
                return use(current);
            }
            hold(current);
            return current;
        });
    }

    void hold(SecretVersion<T> version) {
        lock.locked(() -> {
            events.freshSuccess(version);
            slot = new Slot<>(Optional.of(version));
            notifier.notifyIfNew(version);
        });
    }

    /** Leaves a new empty slot, also when it was empty already. */
    Slot<T> clear() {
        return lock.locked(() -> {
            Slot<T> empty = new Slot<>(Optional.empty());
            slot = empty;
            return empty;
        });
    }

    /** Drops the held version, if any, when a refresh is due. */
    void clearIfDue() {
        if (timer.isDue()) {
            lock.locked(() -> {
                if (!slot.isEmpty() && timer.isDue()) {
                    clear();
                }
            });
        }
    }

    /** Checks again that the refresh is due: another thread may have done it while this one waited for the lock. */
    private void refreshIfDue() {
        if (!timer.isDue()) {
            return;
        }
        try {
            refresh();
        } catch (Exception e) {
            timer.postpone();
            events.timedRefreshFailure(source.secretName(), e);
        }
    }

    private SecretVersion<T> use(SecretVersion<T> version) {
        events.cachedSuccess(version);
        return version;
    }

    /** What the cache holds between two changes. Compared by identity, so it isn't a record. */
    static final class Slot<T> {

        private final Optional<SecretVersion<T>> version;

        private Slot(Optional<SecretVersion<T>> version) {
            this.version = version;
        }

        Optional<SecretVersion<T>> version() {
            return version;
        }

        boolean isEmpty() {
            return version.isEmpty();
        }
    }
}
