package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.util.UUID;

final class WatchDittoPdlProtocol {
    static final String CAPABILITY = "ditto_pdl_set_v1";
    static final String ACK = "ditto_pdl_set_ack";
    static final long TIMEOUT_MILLIS = 90_000L;

    private String pendingId;
    private long startedAt;

    static boolean supported(JSONObject watchInfo) {
        JSONObject payload = watchInfo == null ? null : watchInfo.optJSONObject("payload");
        JSONArray caps = payload == null ? null : payload.optJSONArray("caps");
        if (caps == null) return false;
        for (int i = 0; i < caps.length(); i++) {
            if (CAPABILITY.equals(caps.optString(i))) return true;
        }
        return false;
    }

    JSONObject begin(String pdl, long nowMillis, long elapsedMillis) throws JSONException {
        if (pendingId != null) throw new IllegalStateException("A PDL update is already pending.");
        if (pdl == null || pdl.trim().isEmpty()) throw new IllegalArgumentException("Paste a PDL first.");
        String identity = pdl.trim();
        if (identity.length() > 16384) throw new IllegalArgumentException("PDL is too large.");
        DittoCommunityLicense.parse(identity, nowMillis);
        String id = UUID.randomUUID().toString();
        JSONObject payload = new JSONObject().put("requestId", id)
                .put("source", "custom").put("pdl", identity);
        JSONObject request = new JSONObject().put("vers", 1).put("msgType", "ditto_pdl_set")
                .put("msgUid", UUID.randomUUID().toString())
                .put("t", Instant.ofEpochMilli(nowMillis).toString())
                .put("src", "atak").put("payload", payload);
        pendingId = id;
        startedAt = elapsedMillis;
        return request;
    }

    String acknowledge(JSONObject payload, long elapsedMillis) {
        if (pendingId == null || payload == null
                || !pendingId.equals(payload.optString("requestId"))
                || !(payload.opt("ok") instanceof Boolean)) return null;
        if (elapsedMillis - startedAt >= TIMEOUT_MILLIS) return timeout(elapsedMillis);
        boolean ok = payload.optBoolean("ok");
        String result = payload.optString("result");
        if (!ok && "unknown".equals(result) && "apply_unknown".equals(payload.optString("error"))
                && !payload.has("saved")) {
            pendingId = null;
            return "Watch PDL outcome is unknown. Check the watch before retrying.";
        }
        if (!(payload.opt("saved") instanceof Boolean)) return null;
        boolean saved = payload.optBoolean("saved");
        if (ok && saved && "applied".equals(result)
                && "custom".equals(payload.optString("source"))) {
            pendingId = null;
            return "Watch PDL applied.";
        }
        if (ok && saved && "saved_pending".equals(result)
                && "custom".equals(payload.optString("source"))) {
            pendingId = null;
            return "Watch PDL saved; activates when Ditto runs.";
        }
        if (!ok && "rejected".equals(result) && !saved) {
            pendingId = null;
            return rejection(payload.optString("error"));
        }
        if (!ok && "failed".equals(result) && "apply_failed".equals(payload.optString("error"))) {
            pendingId = null;
            return saved ? "Watch saved the PDL, but Ditto could not apply it."
                    : "Watch could not save or apply the PDL.";
        }
        return null;
    }

    String timeout(long elapsedMillis) {
        if (pendingId == null || elapsedMillis - startedAt < TIMEOUT_MILLIS) return null;
        pendingId = null;
        return "Watch did not confirm the PDL. Its outcome is unknown.";
    }

    boolean pending() { return pendingId != null; }
    void clear() { pendingId = null; }

    private static String rejection(String code) {
        switch (code) {
            case "invalid_identity": return "Watch rejected the PDL: invalid or expired.";
            case "locked": return "Watch network settings are locked.";
            case "unauthorized": return "Watch settings are managed by another phone.";
            case "gateway_mode": return "PDL cannot be changed in gateway mode.";
            case "busy": return "Ditto is busy. Check the watch and try again.";
            case "unavailable": return "Watch Ditto PDL control is unavailable.";
            default: return "Watch rejected the PDL request.";
        }
    }
}
