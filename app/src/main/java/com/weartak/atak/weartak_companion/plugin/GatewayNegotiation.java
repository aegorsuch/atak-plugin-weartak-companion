package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONObject;

/** A transport-ready bond is not a compatible gateway session. */
final class GatewayNegotiation {
    static final long TIMEOUT_MS = 10000;
    private enum Phase { STOPPED, WATCH_STARTUP, GATEWAY_ACK, READY }
    private String token;
    private long bleSession = -1;
    private long deadline;
    private Phase phase = Phase.STOPPED;

    void waitForWatchInfo(long bleSession, long now) {
        if (bleSession < 0) throw new IllegalArgumentException("BLE session is not ready");
        clear();
        this.bleSession = bleSession;
        phase = Phase.WATCH_STARTUP;
        deadline = now + TIMEOUT_MS;
    }
    boolean waitingForWatchInfo(long currentBleSession) {
        return currentBleSession >= 0 && currentBleSession == bleSession && phase == Phase.WATCH_STARTUP;
    }
    boolean beginWhenWatchReady(JSONObject envelope, String token, long currentBleSession, long now) {
        if (!waitingForWatchInfo(currentBleSession) || now >= deadline
                || !"watch_info".equals(envelope.optString("msgType"))
                || envelope.optJSONObject("payload") == null) return false;
        this.token = token;
        phase = Phase.GATEWAY_ACK;
        deadline = now + TIMEOUT_MS;
        return true;
    }
    boolean acknowledge(JSONObject envelope, long currentBleSession, long now) {
        if ((phase != Phase.GATEWAY_ACK && phase != Phase.READY)
                || (phase == Phase.GATEWAY_ACK && now >= deadline)
                || token == null || currentBleSession != bleSession
                || !token.equals(envelope.optString("session"))
                || envelope.optInt("version") != 1 || !envelope.optBoolean("mapPosition")
                || !envelope.optBoolean("emergency") || !envelope.optBoolean("chat")
                || envelope.optString("uid").trim().isEmpty()
                || envelope.optString("callsign").trim().isEmpty()) return false;
        phase = Phase.READY;
        return true;
    }
    boolean accepts(String token, long currentBleSession) {
        return phase == Phase.READY && this.token != null
                && this.token.equals(token) && bleSession == currentBleSession;
    }
    boolean timedOut(long currentBleSession, long now) {
        return currentBleSession >= 0 && currentBleSession == bleSession
                && (phase == Phase.WATCH_STARTUP || phase == Phase.GATEWAY_ACK) && now >= deadline;
    }
    void clear() {
        token = null;
        bleSession = -1;
        deadline = 0;
        phase = Phase.STOPPED;
    }
}
