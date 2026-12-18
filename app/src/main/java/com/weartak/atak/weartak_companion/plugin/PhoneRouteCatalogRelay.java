package com.weartak.atak.weartak_companion.plugin;

import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.statesaver.StateSaverPublisher;

import java.util.LinkedHashMap;
import java.util.Map;

/** Publishes session-bound route upserts and explicit revision-scoped removals. */
final class PhoneRouteCatalogRelay {
    private static final String TAG = "WTK/PhoneRoutes";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MapView map;
    private final GarminRouteMapSource source;
    private final PhoneRouteCatalog catalog = new PhoneRouteCatalog();
    private final Map<String, Target> targets = new LinkedHashMap<>();
    private volatile boolean started;
    private boolean refreshQueued;
    private boolean awaitingRestore;
    private String lastError;

    private static final class Target {
        final WearTakBleClient client;
        final long session;
        final String gatewaySession;
        boolean partialSupported;
        boolean deletionSupported;
        final PhoneRouteCatalog.Peer state = new PhoneRouteCatalog.Peer();
        Target(WearTakBleClient client, long session, String gatewaySession, boolean partialSupported,
                boolean deletionSupported) {
            this.client = client;
            this.session = session;
            this.gatewaySession = gatewaySession;
            this.partialSupported = partialSupported;
            this.deletionSupported = deletionSupported;
        }
    }

    private final Runnable pump = new Runnable() {
        @Override public void run() {
            if (!started) return;
            if (awaitingRestore && StateSaverPublisher.isFinished()) refresh();
            for (Target target : targets.values()) {
                if (target.session != target.client.getReadySession()
                        || !target.client.gatewayTxIdle() || !StateSaverPublisher.isFinished()) continue;
                try {
                    catalog.discardReappearedRemovals(target.state, source::containsUid);
                    String json = catalog.pending(target.state, target.gatewaySession,
                            target.partialSupported, target.deletionSupported);
                    if (json != null) {
                        if (target.client.writeJsonLineToWatch(json, target.session))
                            catalog.accepted(target.state);
                        else
                            report("Route output blocked; retrying.");
                    }
                } catch (org.json.JSONException | IllegalArgumentException | IllegalStateException e) {
                    report("Route catalog not sent: " + e.getMessage());
                }
            }
            main.postDelayed(this, 250);
        }
    };

    PhoneRouteCatalogRelay(MapView map) {
        this.map = map;
        source = new GarminRouteMapSource(map);
        source.setObserveRefreshEvents(true);
        source.setRouteRemoved(uid -> {
            if (!started || !StateSaverPublisher.isFinished()) return;
            for (Target target : targets.values()) {
                if (target.deletionSupported) catalog.removed(target.state, uid);
            }
        });
    }

    void start() {
        if (started || map == null) return;
        started = true;
        source.setRefreshed(this::queueRefresh);
        source.subscribe(route -> { }, key -> { }, message -> { });
        refresh();
        main.post(pump);
    }

    void stop() {
        started = false;
        main.removeCallbacksAndMessages(null);
        source.unsubscribe();
        targets.clear();
        refreshQueued = false;
        awaitingRestore = false;
    }

    void ready(String key, WearTakBleClient client, long session, String gatewaySession,
            boolean partialSupported, boolean deletionSupported) {
        if (!started || client == null || session < 0 || session != client.getReadySession()) return;
        Target existing = targets.get(key);
        if (existing != null && existing.client == client && existing.session == session
                && java.util.Objects.equals(existing.gatewaySession, gatewaySession)) {
            if (existing.partialSupported != partialSupported
                    || existing.deletionSupported != deletionSupported) {
                catalog.reset(existing.state);
                reportSupport(partialSupported, deletionSupported);
            }
            existing.partialSupported = partialSupported;
            existing.deletionSupported = deletionSupported;
            return;
        }
        targets.put(key, new Target(client, session, gatewaySession, partialSupported, deletionSupported));
        refresh();
        reportSupport(partialSupported, deletionSupported);
    }

    private void reportSupport(boolean partialSupported, boolean deletionSupported) {
        if (!partialSupported) report("Route sync requires an updated watch.");
        else if (!deletionSupported) report("Route updates only; update watch to sync deletions.");
    }

    void disconnected(String key) { targets.remove(key); }

    private synchronized void queueRefresh() {
        if (!started || refreshQueued) return;
        refreshQueued = true;
        main.post(() -> {
            synchronized (PhoneRouteCatalogRelay.this) { refreshQueued = false; }
            refresh();
        });
    }

    private void refresh() {
        if (!started) return;
        try {
            awaitingRestore = !catalog.refresh(StateSaverPublisher.isFinished(), source::snapshotStrict);
            lastError = null;
        } catch (IllegalArgumentException e) {
            try {
                catalog.updatePartial(source.snapshotPartial());
                awaitingRestore = false;
                report("Route catalog incomplete; compatible watches update valid routes only.");
            } catch (org.json.JSONException | RuntimeException partialError) {
                catalog.invalidate();
                report("Route catalog not sent: " + partialError.getMessage());
            }
        } catch (org.json.JSONException | RuntimeException e) {
            catalog.invalidate();
            report("Route catalog not sent: " + e.getMessage());
        }
    }

    private void report(String message) {
        if (targets.isEmpty()) return;
        if (message.equals(lastError)) return;
        lastError = message;
        LogX.w(TAG, message);
        Toast.makeText(map.getContext(), message, Toast.LENGTH_LONG).show();
    }
}
