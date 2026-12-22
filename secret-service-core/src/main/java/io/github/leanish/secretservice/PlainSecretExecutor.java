/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice;

import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/** Runs actions once with the version it holds, which only a refresh changes. */
final class PlainSecretExecutor<T> implements SecretExecutor<T> {

    private final SecretSource<T> source;
    private final RefreshTimer timer;
    private final UpdateNotifier<T> notifier;
    private final LifecycleEvents events;
    private final ExecutorLock lock;
    private volatile Optional<SecretVersion<T>> working = Optional.empty();

    PlainSecretExecutor(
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

    @Override
    public <R extends @Nullable Object, E extends Exception> R run(SecretAction<? super T, R, E> action) throws E {
        Objects.requireNonNull(action, "action");
        lock.refuseListeners();
        return action.apply(versionToRunWith().value());
    }

    @Override
    public void updateLatest() {
        lock.refuseListeners();
        lock.locked(this::refresh);
    }

    private SecretVersion<T> versionToRunWith() {
        if (working.isEmpty()) {
            return lock.locked(() -> working.map(this::use).orElseGet(this::refresh));
        }
        if (timer.isDue()) {
            lock.locked(this::refreshIfDue);
        }
        return use(working.orElseThrow());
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

    /** Reads the current version and holds it from now on, unless it is the one already held. */
    private SecretVersion<T> refresh() {
        SecretVersion<T> current = source.current();
        if (working.filter(current::isSameAs).isPresent()) {
            return use(current);
        }
        events.freshSuccess(current);
        working = Optional.of(current);
        notifier.notifyIfNew(current);
        return current;
    }

    private SecretVersion<T> use(SecretVersion<T> version) {
        events.cachedSuccess(version);
        return version;
    }
}
