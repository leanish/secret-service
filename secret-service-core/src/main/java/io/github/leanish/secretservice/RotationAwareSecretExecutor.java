/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * Runs actions with the version it holds and, when the action rejects it, once more with another one.
 *
 * <p>Threads run actions freely. What orders their effects is the state: each run remembers the state object it started
 * from, and may change the executor only while that object, or the empty one its own recovery left, is still current.
 * Every change makes a new object, so holding a version again is another state. So does starting a recovery with nothing
 * held: an older one that left the executor so can't adopt any more.
 */
final class RotationAwareSecretExecutor<T> implements SecretExecutor<T> {

    private final Class<? extends Exception> trigger;
    private final SecretSource<T> source;
    private final RefreshTimer timer;
    private final UpdateNotifier<T> notifier;
    private final LifecycleEvents events;
    private final ExecutorLock lock;
    private volatile State<T> state = new Empty<>();
    /** What runs rejected in the current state join. Only used under the lock. */
    private Optional<Recovery> ongoingRecovery = Optional.empty();

    RotationAwareSecretExecutor(
            Class<? extends Exception> trigger,
            SecretSource<T> source,
            RefreshTimer timer,
            UpdateNotifier<T> notifier,
            LifecycleEvents events,
            ExecutorLock lock) {
        this.trigger = trigger;
        this.source = source;
        this.timer = timer;
        this.notifier = notifier;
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
        lock.locked(() -> become(new Empty<>()));
    }

    private Attempt firstAttempt() {
        if (timer.isDue()) {
            lock.locked(() -> {
                if (state instanceof Holding && timer.isDue()) {
                    become(new Empty<>());
                }
            });
        }
        State<T> start = state;
        if (start instanceof Holding<T> holding) {
            return new HeldAttempt(holding);
        }
        // Not shared with other runs: each one that finds nothing held asks the store.
        Recovery own = new Recovery(start);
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

    private void become(State<T> next) {
        state = next;
        ongoingRecovery = Optional.empty();
    }

    /** The recovery from the current state: the ongoing one, or a new one that others can join. */
    private Recovery recoverFromHere() {
        return lock.locked(() -> {
            Recovery recovery = ongoingRecovery.orElseGet(this::startRecovery);
            ongoingRecovery = Optional.of(recovery);
            return recovery;
        });
    }

    private Recovery startRecovery() {
        if (state instanceof Empty) {
            become(new Empty<>());
        }
        return new Recovery(state);
    }

    private sealed interface State<T> { }

    private static final class Empty<T> implements State<T> { }

    private static final class Holding<T> implements State<T> {

        private final SecretVersion<T> version;

        Holding(SecretVersion<T> version) {
            this.version = version;
        }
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

    /** Tries the version the executor holds. */
    private final class HeldAttempt extends Attempt {

        private final Holding<T> held;

        HeldAttempt(Holding<T> held) {
            super(held.version);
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
            if (recovery.start != held && recovery.start instanceof Holding<T> newer) {
                return Optional.of(new HeldAttempt(newer));
            }
            return recovery.next(version());
        }

        @Override
        void failedAgain(boolean rejected) {
            if (rejected) {
                lock.locked(() -> {
                    if (state == held) {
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
            State<T> now = state;
            if (now != recovery.start && now instanceof Holding<T> newer) {
                return Optional.of(new HeldAttempt(newer));
            }
            return recovery.next(version());
        }

        @Override
        void failedAgain(boolean rejected) {
            recovery.fail();
        }
    }

    /** What is read to replace one state. Runs that share it read each version once and settle its outcome together. */
    private final class Recovery {

        private final State<T> start;
        private final SharedCall<SecretVersion<T>> current =
                new SharedCall<>(source.secretName(), source::current);
        private final SharedCall<Optional<SecretVersion<T>>> previous =
                new SharedCall<>(source.secretName(), source::previous);
        /** The empty state this recovery left after a failure. Another run that shares it may still succeed. */
        private Optional<State<T>> cleared = Optional.empty();

        Recovery(State<T> start) {
            this.start = start;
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
                if (state == start || cleared.filter(empty -> state == empty).isPresent()) {
                    events.freshSuccess(version);
                    become(new Holding<>(version));
                    notifier.notifyIfNew(version);
                }
            });
        }

        /** Drops the version held at the start, and lets later rejections start another recovery. */
        void fail() {
            lock.locked(() -> {
                if (state == start && start instanceof Holding) {
                    Empty<T> empty = new Empty<>();
                    cleared = Optional.of(empty);
                    become(empty);
                } else if (ongoingRecovery.filter(ongoing -> ongoing == this).isPresent()) {
                    ongoingRecovery = Optional.empty();
                }
            });
        }
    }
}
