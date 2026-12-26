/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import io.github.leanish.secretservice.RefreshTimer.Schedule;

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
     * <p>If the read fails, it keeps the held version while that one can be used, and otherwise drops it and throws. If
     * something else changed the cache meanwhile, whatever the read ended with is ignored.
     *
     * @param accept what to do, under the lock, with a version that isn't the held one. It returns the slot it leaves
     * @return that version and slot, if this call found one
     */
    Optional<Found<T>> refreshIfDue(Function<SecretVersion<T>, Slot<T>> accept) {
        if (!isDue(slot)) {
            return Optional.empty();
        }
        if (!isUsable(slot)) {
            refreshing.lock();
        } else if (!refreshing.tryLock()) {
            return Optional.empty();
        }
        try {
            // Another run may have refreshed it before this one got here.
            Slot<T> start = slot;
            return isDue(start) ? readAgain(start, accept) : Optional.empty();
        } finally {
            refreshing.unlock();
        }
    }

    /**
     * Leaves the held version for the other runs while the caller tries a newer one, or drops it if its interval has passed: the
     * store works, so there is no reason to go on with it.
     */
    Slot<T> makeWayForNewer() {
        return lock.locked(() -> {
            Slot<T> held = slot;
            held.schedule = held.schedule.map(schedule -> timer.retryingLater(schedule, false));
            return isUsable(held) ? held : clear();
        });
    }

    /** Reads the current version and holds it from now on, unless it is the one already held. */
    SecretVersion<T> refresh() {
        return lock.locked(() -> {
            SecretVersion<T> current = source.current();
            if (slot.holds(current)) {
                // A new slot, so an older refresh by time that is still going on can't bring its own time back.
                slot = newSlot(Optional.of(current));
                return use(current);
            }
            hold(current);
            return current;
        });
    }

    Slot<T> hold(SecretVersion<T> version) {
        return lock.locked(() -> {
            events.freshSuccess(version);
            Slot<T> held = newSlot(Optional.of(version));
            slot = held;
            notifier.notifyIfNew(version);
            return held;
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

    private Optional<Found<T>> readAgain(Slot<T> start, Function<SecretVersion<T>, Slot<T>> accept) {
        SecretVersion<T> current;
        try {
            current = source.current();
        } catch (Exception e) {
            if (dropsAfterFailure(start, e)) {
                throw e;
            }
            return Optional.empty();
        }
        return lock.locked(() -> {
            if (slot != start) {
                return Optional.empty();
            }
            if (start.holds(current)) {
                start.schedule = Optional.of(timer.startingAt(current.readAt()));
                return Optional.empty();
            }
            return Optional.of(new Found<>(current, accept.apply(current)));
        });
    }

    /** Decides and reports what a failed refresh means for the version it was for, unless that one was replaced. */
    private boolean dropsAfterFailure(Slot<T> start, Exception failure) {
        AfterFailure outcome = lock.locked(() -> {
            if (slot != start) {
                return AfterFailure.REPLACED;
            }
            start.schedule = start.schedule.map(schedule -> timer.retryingLater(schedule, true));
            if (isUsable(start)) {
                return AfterFailure.KEPT;
            }
            clear();
            return AfterFailure.DROPPED;
        });
        switch (outcome) {
            case KEPT -> events.timedRefreshFailure(source.secretName(), failure);
            case DROPPED -> events.staleVersionDropped(source.secretName(), failure);
            case REPLACED -> { }
        }
        return outcome == AfterFailure.DROPPED;
    }

    private enum AfterFailure { KEPT, DROPPED, REPLACED }

    private boolean isDue(Slot<T> held) {
        return held.schedule.filter(timer::isDue).isPresent();
    }

    private boolean isUsable(Slot<T> held) {
        return held.schedule.filter(timer::isUsable).isPresent();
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
        return new Slot<>(version, new SharedCall<>(source.secretName(), source::current),
                version.map(held -> timer.startingAt(held.readAt())));
    }

    private SecretVersion<T> use(SecretVersion<T> version) {
        events.cachedSuccess(version);
        return version;
    }

    /** A version that a refresh by time read, and the slot it left: only whoever finds that slot may still change the cache. */
    record Found<T>(SecretVersion<T> version, Slot<T> slot) { }

    /** What the cache holds between two changes. Compared by identity, so it isn't a record. */
    static final class Slot<T> {

        private final Optional<SecretVersion<T>> version;
        /** Only called when the slot is empty and an executor wants what the store has. */
        private final SharedCall<SecretVersion<T>> firstRead;
        /** When to read the version again, empty if there is none. Only changed under the lock. */
        private volatile Optional<Schedule> schedule;

        private Slot(
                Optional<SecretVersion<T>> version, SharedCall<SecretVersion<T>> firstRead, Optional<Schedule> schedule) {
            this.version = version;
            this.firstRead = firstRead;
            this.schedule = schedule;
        }

        Optional<SecretVersion<T>> version() {
            return version;
        }

        boolean isEmpty() {
            return version.isEmpty();
        }

        boolean holds(SecretVersion<T> other) {
            return version.filter(other::isSameAs).isPresent();
        }
    }
}
