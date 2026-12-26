/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import io.github.leanish.secretservice.SecretCache.Slot;

/**
 * Runs actions with the version its cache holds and, when the action rejects it, once more with another one.
 *
 * <p>Threads run actions freely. What orders their effects is the cache's slot: each run remembers the one it started from,
 * and may change the cache only while that slot, or the empty one its own recovery left, is still there. Starting a recovery
 * with nothing held also makes a new slot: an older one that left the cache so can't adopt any more.
 */
final class RotationAwareSecretExecutor<T> implements SecretExecutor<T> {

    private final Class<? extends Exception> trigger;
    private final SecretSource<T> source;
    private final SecretCache<T> cache;
    private final LifecycleEvents events;
    private final ExecutorLock lock;
    /** What runs rejected in the slot it started from join, while the cache has that slot. Only used under the lock. */
    private Optional<Recovery> ongoingRecovery = Optional.empty();

    RotationAwareSecretExecutor(
            Class<? extends Exception> trigger,
            SecretSource<T> source,
            SecretCache<T> cache,
            LifecycleEvents events,
            ExecutorLock lock) {
        this.trigger = trigger;
        this.source = source;
        this.cache = cache;
        this.events = events;
        this.lock = lock;
    }

    @Override
    public <R extends @Nullable Object, E extends Exception> R run(SecretAction<? super T, R, E> action) throws E {
        Objects.requireNonNull(action, "action");
        lock.refuseListeners();
        Attempt first = firstAttempt();
        R result;
        try {
            result = action.apply(first.version().value());
        } catch (Exception e) {
            if (!trigger.isInstance(e)) {
                throw e;
            }
            first.reportRejection();
            Optional<Attempt> second = attemptAfter(first, e);
            if (second.isEmpty()) {
                throw e;
            }
            return runAgain(second.get(), action, e);
        }
        first.succeeded();
        return result;
    }

    @Override
    public void updateLatest() {
        lock.refuseListeners();
        lock.locked(() -> {
            cache.clear();
            // It keeps the versions it read, and nothing can join it any more.
            ongoingRecovery = Optional.empty();
        });
    }

    private Attempt firstAttempt() {
        return cache.refreshIfDue(newer -> cache.makeWayForNewer())
                .map(found -> firstReadFrom(found.slot(), found::version))
                .orElseGet(() -> firstAttemptFrom(cache.slot()));
    }

    private Attempt firstAttemptFrom(Slot<T> start) {
        return start.version().<Attempt>map(version -> new HeldAttempt(version, start))
                .orElseGet(() -> firstReadFrom(start, source::current));
    }

    /** Tries what this reads. Not shared with other runs: each one that finds nothing held asks the store. */
    private Attempt firstReadFrom(Slot<T> start, Supplier<SecretVersion<T>> readCurrent) {
        Recovery own = new Recovery(start, readCurrent, false);
        return new FetchedAttempt(own.current.get(), own);
    }

    /** What to try after a rejection. A failure to find out is added to the rejection, which the run then throws. */
    private Optional<Attempt> attemptAfter(Attempt rejected, Exception rejection) {
        try {
            return rejected.next();
        } catch (Exception e) {
            suppress(rejection, e);
            return Optional.empty();
        }
    }

    private <R extends @Nullable Object, E extends Exception> R runAgain(
            Attempt second, SecretAction<? super T, R, E> action, Exception firstRejection) throws E {
        R result;
        boolean succeeded = false;
        boolean rejected = false;
        try {
            result = action.apply(second.version().value());
            succeeded = true;
        } catch (Exception e) {
            rejected = trigger.isInstance(e);
            if (rejected) {
                second.reportRejection();
            }
            suppress(e, firstRejection);
            throw e;
        } finally {
            if (!succeeded) {
                second.failedAgain(rejected);
            }
        }
        second.succeeded();
        return result;
    }

    @SuppressWarnings("ReferenceEquality") // an exception can't suppress itself
    private static void suppress(Exception thrown, Exception other) {
        if (thrown != other) {
            thrown.addSuppressed(other);
        }
    }

    /** The recovery from the current slot: the ongoing one, or a new one that others can join. */
    private Recovery recoverFromHere() {
        return lock.locked(() -> {
            Recovery recovery = ongoingRecovery.filter(ongoing -> ongoing.start == cache.slot())
                    .orElseGet(this::startRecovery);
            ongoingRecovery = Optional.of(recovery);
            return recovery;
        });
    }

    private Recovery startRecovery() {
        Slot<T> held = cache.slot();
        return new Recovery(held.isEmpty() ? cache.clear() : held, source::current, true);
    }

    /** Tries what another run or a refresh put in the cache after the slot a run started from, if anything. */
    private Optional<Attempt> heldSince(Slot<T> start, Slot<T> now) {
        return now == start ? Optional.empty() : now.version().map(version -> new HeldAttempt(version, now));
    }

    /** One version being tried, and what the outcome changes. */
    private abstract class Attempt {

        private final SecretVersion<T> version;

        Attempt(SecretVersion<T> version) {
            this.version = version;
        }

        final SecretVersion<T> version() {
            return version;
        }

        abstract void succeeded();

        abstract void reportRejection();

        /** What to try after this version was rejected, if anything. */
        abstract Optional<Attempt> next();

        /** The run ends with a failure of this version, which was its second attempt. */
        abstract void failedAgain(boolean rejected);
    }

    /** Tries the version the cache holds. */
    private final class HeldAttempt extends Attempt {

        private final Slot<T> held;

        HeldAttempt(SecretVersion<T> version, Slot<T> held) {
            super(version);
            this.held = held;
        }

        @Override
        void succeeded() {
            events.cachedSuccess(version());
        }

        @Override
        void reportRejection() {
            events.cachedFailure(version());
        }

        @Override
        Optional<Attempt> next() {
            Recovery recovery = recoverFromHere();
            return heldSince(held, recovery.start).or(() -> recovery.next(version()));
        }

        @Override
        void failedAgain(boolean rejected) {
            if (rejected) {
                lock.locked(() -> {
                    if (cache.slot() == held) {
                        recoverFromHere().fail();
                    }
                });
            }
        }
    }

    /** Tries a version that was just read. */
    private final class FetchedAttempt extends Attempt {

        private final Recovery recovery;

        FetchedAttempt(SecretVersion<T> version, Recovery recovery) {
            super(version);
            this.recovery = recovery;
        }

        @Override
        void succeeded() {
            recovery.adopt(version());
        }

        @Override
        void reportRejection() {
            events.freshFailure(version());
        }

        @Override
        Optional<Attempt> next() {
            return heldSince(recovery.start, cache.slot()).or(() -> recovery.next(version()));
        }

        @Override
        void failedAgain(boolean rejected) {
            if (rejected && recovery.start.holds(version())) {
                recovery.rejectStart();
            }
            recovery.fail();
        }
    }

    /** What is read to replace one slot. Runs that share it read each version once and settle its outcome together. */
    private final class Recovery {

        private final Slot<T> start;
        /** Only used under the lock. */
        private boolean startRejected;
        private final SharedCall<SecretVersion<T>> current;
        private final SharedCall<Optional<SecretVersion<T>>> previous =
                new SharedCall<>(source.secretName(), source::previous);
        /** The empty slot this recovery left after a failure. Another run that shares it may still succeed. */
        private Optional<Slot<T>> cleared = Optional.empty();

        /**
         * Starts from this slot.
         *
         * @param startRejected whether the version there, if any, was rejected, so it has to go when nothing else works. If not,
         *        this only tries a newer one, and the one there still serves the other runs
         */
        Recovery(Slot<T> start, Supplier<SecretVersion<T>> readCurrent, boolean startRejected) {
            this.start = start;
            this.startRejected = startRejected;
            this.current = new SharedCall<>(source.secretName(), readCurrent);
        }

        /** Says that the version held at the start doesn't work after all. */
        void rejectStart() {
            lock.locked(() -> {
                startRejected = true;
            });
        }

        /** The current version, unless it is the rejected one; then the previous version, unless that is the same. */
        Optional<Attempt> next(SecretVersion<T> rejected) {
            Optional<SecretVersion<T>> candidate = Optional.empty();
            try {
                candidate = Optional.of(current.get()).filter(version -> !version.isSameAs(rejected))
                        .or(() -> previous.get().filter(version -> !version.isSameAs(rejected)));
            } finally {
                if (candidate.isEmpty()) {
                    fail();
                }
            }
            return candidate.map(version -> new FetchedAttempt(version, this));
        }

        void adopt(SecretVersion<T> version) {
            lock.locked(() -> {
                Slot<T> now = cache.slot();
                if (now == start || cleared.filter(empty -> now == empty).isPresent()) {
                    cache.hold(version);
                    ongoingRecovery = Optional.empty();
                }
            });
        }

        /** Drops the version held at the start, if it was rejected, and lets later rejections start another recovery. */
        void fail() {
            lock.locked(() -> {
                if (startRejected && cache.slot() == start && !start.isEmpty()) {
                    cleared = Optional.of(cache.clear());
                    ongoingRecovery = Optional.empty();
                } else if (ongoingRecovery.filter(ongoing -> ongoing == this).isPresent()) {
                    ongoingRecovery = Optional.empty();
                }
            });
        }
    }
}
