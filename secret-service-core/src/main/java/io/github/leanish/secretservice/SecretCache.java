/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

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
    /** Held by the run that refreshes by time, while it reads the store. Taken before the executor's lock, never after. */
    private final ReentrantLock refreshing = new ReentrantLock();
    private volatile Slot<T> slot;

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
        this.slot = newSlot(Optional.empty());
    }

    /** What it holds now, which may be nothing. It never reads the store. */
    Slot<T> slot() {
        return slot;
    }

    /** The held version, after reading it if there is none or a refresh is due. */
    SecretVersion<T> get() {
        refreshIfDue(this::hold);
        Slot<T> start = slot;
        return start.version().map(this::use).orElseGet(() -> readFrom(start));
    }

    /**
     * When a refresh is due, reads the current version. One run at a time does it, and the others wait for it only if the
     * held version can't be used any more.
     *
     * <p>If the read fails, it keeps the held version while that one can be used, and otherwise drops it and throws.
     *
     * @param replace what to do, under the lock, with a version that isn't the held one
     * @return that version, if this call found one and nobody changed the cache meanwhile
     */
    Optional<SecretVersion<T>> refreshIfDue(Consumer<SecretVersion<T>> replace) {
        if (slot.isEmpty() || !timer.isDue()) {
            return Optional.empty();
        }
        if (!timer.isUsable()) {
            refreshing.lock();
        } else if (!refreshing.tryLock()) {
            return Optional.empty();
        }
        try {
            // Another run may have refreshed it before this one got here.
            Slot<T> start = slot;
            return start.isEmpty() || !timer.isDue()
                    ? Optional.empty()
                    : currentUnlessItFails(start)
                            .filter(current -> !start.holds(current))
                            .filter(current -> changeFrom(start, () -> replace.accept(current)));
        } finally {
            refreshing.unlock();
        }
    }

    /** Reads the current version and holds it from now on, unless it is the one already held. */
    SecretVersion<T> refresh() {
        return lock.locked(() -> {
            SecretVersion<T> current = source.current();
            if (slot.holds(current)) {
                return use(current);
            }
            hold(current);
            return current;
        });
    }

    void hold(SecretVersion<T> version) {
        lock.locked(() -> {
            events.freshSuccess(version);
            slot = newSlot(Optional.of(version));
            notifier.notifyIfNew(version);
        });
    }

    /** Leaves a new empty slot, also when it was empty already. */
    Slot<T> clear() {
        return lock.locked(() -> {
            Slot<T> empty = newSlot(Optional.empty());
            slot = empty;
            return empty;
        });
    }

    /** Runs that find the same empty slot share one read, without the lock, so none waits for another one's failure first. */
    private SecretVersion<T> readFrom(Slot<T> empty) {
        SecretVersion<T> current;
        try {
            current = empty.firstRead.get();
        } catch (Exception e) {
            changeFrom(empty, this::clear);
            throw e;
        }
        return changeFrom(empty, () -> hold(current)) ? current : use(slot.version().orElse(current));
    }

    private Optional<SecretVersion<T>> currentUnlessItFails(Slot<T> start) {
        try {
            return Optional.of(source.current());
        } catch (Exception e) {
            timer.postpone();
            if (!timer.isUsable()) {
                if (changeFrom(start, this::clear)) {
                    events.staleVersionDropped(source.secretName(), e);
                }
                throw e;
            }
            events.timedRefreshFailure(source.secretName(), e);
            return Optional.empty();
        }
    }

    /** Makes the change if the cache still has this slot, and says whether it did. */
    private boolean changeFrom(Slot<T> start, Runnable change) {
        return lock.locked(() -> {
            boolean unchanged = slot == start;
            if (unchanged) {
                change.run();
            }
            return unchanged;
        });
    }

    private Slot<T> newSlot(Optional<SecretVersion<T>> version) {
        return new Slot<>(version, new SharedCall<>(source.secretName(), source::current));
    }

    private SecretVersion<T> use(SecretVersion<T> version) {
        events.cachedSuccess(version);
        return version;
    }

    /** What the cache holds between two changes. Compared by identity, so it isn't a record. */
    static final class Slot<T> {

        private final Optional<SecretVersion<T>> version;
        /** Only made when the slot is empty and an executor wants what the store has. */
        private final SharedCall<SecretVersion<T>> firstRead;

        private Slot(Optional<SecretVersion<T>> version, SharedCall<SecretVersion<T>> firstRead) {
            this.version = version;
            this.firstRead = firstRead;
        }

        Optional<SecretVersion<T>> version() {
            return version;
        }

        boolean isEmpty() {
            return version.isEmpty();
        }

        private boolean holds(SecretVersion<T> other) {
            return version.filter(other::isSameAs).isPresent();
        }
    }
}
