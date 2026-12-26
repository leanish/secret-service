/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.secretservice.testkit;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.leanish.secretservice.RedactedException;
import io.github.leanish.secretservice.SecretLifecycleListener;
import io.github.leanish.secretservice.SecretVersionInfo;

/** Records every event in the order it was reported. */
public final class RecordingLifecycleListener implements SecretLifecycleListener {

    private final List<Event> events = new CopyOnWriteArrayList<>();

    /** The events so far. */
    public List<Event> events() {
        return List.copyOf(events);
    }

    /** The types of the events so far. */
    public List<EventType> eventTypes() {
        return events.stream().map(Event::type).toList();
    }

    /** Forgets the events so far. */
    public void clear() {
        events.clear();
    }

    @Override
    public void onLatestRetrieved(String secretName) {
        events.add(new Event(EventType.LATEST_RETRIEVED, secretName, Optional.empty(), Optional.empty()));
    }

    @Override
    public void onPreviousRetrieved(String secretName) {
        events.add(new Event(EventType.PREVIOUS_RETRIEVED, secretName, Optional.empty(), Optional.empty()));
    }

    @Override
    public void onFreshlyRetrievedSuccess(SecretVersionInfo version) {
        add(EventType.FRESHLY_RETRIEVED_SUCCESS, version);
    }

    @Override
    public void onFreshlyRetrievedFailure(SecretVersionInfo version) {
        add(EventType.FRESHLY_RETRIEVED_FAILURE, version);
    }

    @Override
    public void onCachedSuccess(SecretVersionInfo version) {
        add(EventType.CACHED_SUCCESS, version);
    }

    @Override
    public void onCachedFailure(SecretVersionInfo version) {
        add(EventType.CACHED_FAILURE, version);
    }

    @Override
    public void onUpdateListenerFailure(String secretName, RedactedException failure) {
        events.add(new Event(EventType.UPDATE_LISTENER_FAILURE, secretName, Optional.empty(), Optional.of(failure)));
    }

    @Override
    public void onTimedRefreshFailure(String secretName, RedactedException failure) {
        events.add(new Event(EventType.TIMED_REFRESH_FAILURE, secretName, Optional.empty(), Optional.of(failure)));
    }

    @Override
    public void onStaleVersionDropped(String secretName, RedactedException failure) {
        events.add(new Event(EventType.STALE_VERSION_DROPPED, secretName, Optional.empty(), Optional.of(failure)));
    }

    private void add(EventType type, SecretVersionInfo version) {
        events.add(new Event(type, version.name(), Optional.of(version), Optional.empty()));
    }

    /** Which method of {@link SecretLifecycleListener} was called. */
    public enum EventType {
        LATEST_RETRIEVED,
        PREVIOUS_RETRIEVED,
        FRESHLY_RETRIEVED_SUCCESS,
        FRESHLY_RETRIEVED_FAILURE,
        CACHED_SUCCESS,
        CACHED_FAILURE,
        UPDATE_LISTENER_FAILURE,
        TIMED_REFRESH_FAILURE,
        STALE_VERSION_DROPPED
    }

    /**
     * One reported event.
     *
     * @param name the secret's name, or the property's for an inline value
     * @param version present in the four events about a version
     * @param failure present in the three events about a failure
     */
    public record Event(
            EventType type, String name, Optional<SecretVersionInfo> version, Optional<RedactedException> failure) { }
}
