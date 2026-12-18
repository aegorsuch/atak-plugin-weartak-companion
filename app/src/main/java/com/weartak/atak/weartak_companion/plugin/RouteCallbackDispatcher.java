package com.weartak.atak.weartak_companion.plugin;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Defers map callbacks so ATAK locks are released before routes are scanned. */
final class RouteCallbackDispatcher<T> {
    private static final class Session<T> {
        final AtomicBoolean refreshQueued = new AtomicBoolean();
        final AtomicBoolean eventsQueued = new AtomicBoolean();
        final Map<T, Boolean> events = new ConcurrentHashMap<>();
    }

    private final Consumer<Runnable> schedule;
    private final BiConsumer<T, Boolean> event;
    private final Runnable refresh;
    private volatile Session<T> session;

    RouteCallbackDispatcher(Consumer<Runnable> schedule, BiConsumer<T, Boolean> event,
            Runnable refresh) {
        this.schedule = schedule;
        this.event = event;
        this.refresh = refresh;
    }

    void start() { session = new Session<>(); }

    void stop() { session = null; }

    void onEvent(T item, boolean removed) {
        Session<T> current = session;
        if (current == null) return;
        current.events.put(item, removed);
        queueEvents(current);
    }

    private void queueEvents(Session<T> current) {
        if (!current.eventsQueued.compareAndSet(false, true)) return;
        schedule.accept(() -> {
            if (session != current) return;
            for (Map.Entry<T, Boolean> entry : current.events.entrySet()) {
                if (current.events.remove(entry.getKey(), entry.getValue()))
                    event.accept(entry.getKey(), entry.getValue());
            }
            current.eventsQueued.set(false);
            if (!current.events.isEmpty()) queueEvents(current);
            requestRefresh(current);
        });
    }

    void requestRefresh() {
        Session<T> current = session;
        if (current != null) requestRefresh(current);
    }

    private void requestRefresh(Session<T> current) {
        if (!current.refreshQueued.compareAndSet(false, true)) return;
        schedule.accept(() -> {
            if (session != current) return;
            current.refreshQueued.set(false);
            refresh.run();
        });
    }
}
