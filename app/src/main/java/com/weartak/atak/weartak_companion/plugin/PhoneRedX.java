package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONException;
import org.json.JSONObject;

final class PhoneRedX {
    static final String TYPE = "phone_red_x_state";
    private static final long REFRESH_MILLIS = 10_000;
    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private boolean visible;
    private double lat, lon;
    private long revision;

    static final class Peer {
        long sequence;
        long published = -1;
        long lastSent;
    }

    static String traditionalSession(JSONObject capabilities) {
        if (capabilities == null || !(capabilities.opt("phoneRedXVersion") instanceof Integer)
                || capabilities.optInt("phoneRedXVersion") != 1) return null;
        Object value = capabilities.opt("phoneRedXSession");
        return value instanceof String && ((String) value).matches(UUID_PATTERN) ? (String) value : null;
    }

    void update(boolean visible, double lat, double lon) {
        if (visible && (!Double.isFinite(lat) || Math.abs(lat) > 90
                || !Double.isFinite(lon) || Math.abs(lon) > 180)) {
            throw new IllegalArgumentException("Invalid Red X coordinates");
        }
        if (this.visible != visible || (visible && (this.lat != lat || this.lon != lon))) {
            this.visible = visible;
            this.lat = lat;
            this.lon = lon;
            revision++;
        }
    }

    String pending(Peer peer, String session, long now) throws JSONException {
        if (peer.published == revision && now - peer.lastSent < REFRESH_MILLIS) return null;
        JSONObject payload = new JSONObject().put("version", 1)
                .put("sequence", peer.sequence).put("visible", visible);
        if (visible) payload.put("lat", lat).put("lon", lon);
        return new JSONObject().put("msg_type", TYPE).put("session", session)
                .put("payload", payload).toString();
    }

    void accepted(Peer peer, long now) {
        peer.published = revision;
        peer.lastSent = now;
        peer.sequence++;
    }
}
