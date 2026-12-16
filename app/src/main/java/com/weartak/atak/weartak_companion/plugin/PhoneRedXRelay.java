package com.weartak.atak.weartak_companion.plugin;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import com.atakmap.android.maps.MapView;

import org.json.JSONException;

final class PhoneRedXRelay {
    private static final String TAG = "WTK/PhoneRedX";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MapView map;
    private final PhoneRedX state = new PhoneRedX();
    private WearTakBleClient client;
    private long session = -1;
    private String token;
    private PhoneRedX.Peer peer;
    private String lastError;
    private boolean started;

    private final Runnable pump = new Runnable() {
        @Override public void run() {
            if (!started) return;
            if (client != null && session == client.getReadySession() && client.gatewayTxIdle()) {
                try {
                    if (PhoneRedXMap.update(map, state)) {
                        long now = SystemClock.elapsedRealtime();
                        String json = state.pending(peer, token, now);
                        if (json != null) {
                            if (client.writeJsonLineToWatch(json, session)) {
                                state.accepted(peer, now);
                                lastError = null;
                            } else report("Red X output blocked; retrying.");
                        }
                    }
                } catch (JSONException | IllegalArgumentException e) {
                    report("Red X not sent: " + e.getMessage());
                }
            }
            main.postDelayed(this, 250);
        }
    };

    PhoneRedXRelay(MapView map) { this.map = map; }

    void start() {
        if (started || map == null) return;
        started = true;
        main.post(pump);
    }

    void stop() {
        started = false;
        main.removeCallbacks(pump);
        disconnected();
    }

    void ready(WearTakBleClient client, long session, String token) {
        if (!started || client == null || token == null || session < 0
                || session != client.getReadySession()) return;
        if (this.client == client && this.session == session && token.equals(this.token)) return;
        this.client = client;
        this.session = session;
        this.token = token;
        peer = new PhoneRedX.Peer();
        lastError = null;
    }

    void disconnected() {
        client = null;
        session = -1;
        token = null;
        peer = null;
        lastError = null;
    }

    private void report(String message) {
        if (message.equals(lastError)) return;
        lastError = message;
        LogX.w(TAG, message);
        Toast.makeText(map.getContext(), message, Toast.LENGTH_LONG).show();
    }
}
