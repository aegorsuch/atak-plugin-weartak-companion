package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONObject;
import org.json.JSONException;

import java.util.LinkedHashMap;
import java.util.Map;

/** Admission and callback ownership, independent of Android BLE. Main-thread confined. */
final class GatewayPolicy {
    static final int CAP = 9;
    private final Map<String, Long> peers = new LinkedHashMap<>();
    private long generation;
    private long nextSession;
    private boolean running;

    long start() { stop(); running = true; return generation; }
    void stop() { running = false; ++generation; peers.clear(); }
    boolean current(long token) { return running && generation == token; }
    long admit(String address, boolean manuallySelected, boolean previouslyReadyBonded) {
        if (!running || address == null || address.isEmpty()
                || (!manuallySelected && !previouslyReadyBonded)
                || peers.containsKey(address) || peers.size() >= CAP) return -1;
        long session = ++nextSession;
        peers.put(address, session);
        return session;
    }
    boolean current(long token, String address, long session) {
        Long active = peers.get(address);
        return current(token) && active != null && active == session;
    }
    void remove(String address) { peers.remove(address); }
    static String pairingPreferences(String address) { return "wtk_gateway_pair_" + address; }
    static String retryPreferences(String address) { return "wtk_gateway_retry_" + address; }

    static String hello(String session) throws JSONException {
        return new JSONObject().put("msg_type", "gateway_hello").put("version", 1)
                .put("session", session).put("gatewayBloodhoundVersion", 1)
                .put("phoneRedXVersion", 1).put("phoneRoutePartialVersion", 1)
                .put("phoneRouteDeleteVersion", 1).toString();
    }

    static boolean allowedOutput(String json) {
        try {
            JSONObject env = new JSONObject(json);
            String type = env.optString("msg_type");
            if ("request_watch_info".equals(type)) return env.length() == 1;
            String session = env.optString("session");
            if (!session.matches("[a-zA-Z0-9-]{1,64}")) return false;
            if ("gateway_hello".equals(type)) {
                return env.optInt("version") == 1 && (env.length() == 3
                        || (env.length() == 4 && env.optInt("gatewayBloodhoundVersion") == 1)
                        || (env.length() == 5 && env.optInt("gatewayBloodhoundVersion") == 1
                            && env.optInt("phoneRedXVersion") == 1)
                        || (env.length() == 6 && env.optInt("gatewayBloodhoundVersion") == 1
                            && env.optInt("phoneRedXVersion") == 1
                            && env.optInt("phoneRoutePartialVersion") == 1)
                        || (env.length() == 7 && env.optInt("gatewayBloodhoundVersion") == 1
                            && env.optInt("phoneRedXVersion") == 1
                            && env.optInt("phoneRoutePartialVersion") == 1
                            && PhoneRouteCatalog.supportsDeletion(env)));
            }
            if ("gateway_bloodhound_state".equals(type)) {
                return env.length() == 4 && env.optInt("version") == 1
                        && env.optJSONObject("payload") != null
                        && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4096;
            }
            if ("gateway_bloodhound_result".equals(type)) {
                return (env.length() == 6 || (env.length() == 7 && env.has("error")))
                        && env.optInt("version") == 1 && env.opt("ok") instanceof Boolean
                        && env.optLong("revision", -1) >= 0
                        && env.optString("commandId").matches(
                                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
                        && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4096;
            }
            if (PhoneRouteCatalog.TYPE.equals(type) || PhoneRouteCatalog.PARTIAL_TYPE.equals(type)) {
                JSONObject payload = env.optJSONObject("payload");
                return env.length() == 3 && payload != null && payload.length() == 3
                        && payload.optInt("routeVersion") == 1
                        && payload.optLong("sequence", -1) >= 0
                        && payload.optJSONArray("routes") != null
                        && payload.optJSONArray("routes").length() <= GarminRouteProtocol.MAX_ROUTES
                        && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        <= PhoneRouteCatalog.MAX_BYTES;
            }
            if (PhoneRouteCatalog.DELETE_TYPE.equals(type)) {
                JSONObject payload = env.optJSONObject("payload");
                return env.length() == 3 && payload != null && payload.length() == 5
                        && payload.opt("routeVersion") instanceof Integer
                        && payload.optInt("routeVersion") == 1
                        && (payload.opt("sequence") instanceof Integer
                            || payload.opt("sequence") instanceof Long)
                        && payload.optLong("sequence", -1) >= 0
                        && routeIdentity(payload.opt("serverId"), GarminRouteProtocol.MAX_SERVER_ID_BYTES)
                        && routeIdentity(payload.opt("uid"), GarminRouteProtocol.MAX_UID_BYTES)
                        && payload.opt("revision") instanceof String
                        && payload.getString("revision").matches("[0-9a-f]{64}")
                        && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4096;
            }
            if (PhoneRedX.TYPE.equals(type)) {
                JSONObject payload = env.optJSONObject("payload");
                if (env.length() != 3 || payload == null
                        || !(payload.opt("version") instanceof Integer)
                        || payload.optInt("version") != 1
                        || !(payload.opt("sequence") instanceof Integer
                             || payload.opt("sequence") instanceof Long)
                        || payload.optLong("sequence", -1) < 0
                        || !(payload.opt("visible") instanceof Boolean)) return false;
                if (!payload.optBoolean("visible")) return payload.length() == 3;
                Object lat = payload.opt("lat"), lon = payload.opt("lon");
                if (payload.length() != 5 || !(lat instanceof Number) || !(lon instanceof Number))
                    return false;
                double latitude = ((Number) lat).doubleValue();
                double longitude = ((Number) lon).doubleValue();
                return Double.isFinite(latitude) && Math.abs(latitude) <= 90
                        && Double.isFinite(longitude) && Math.abs(longitude) <= 180;
            }
            return "gateway_cot".equals(type) && env.length() == 3
                    && !env.optString("cot").isEmpty()
                    && env.getString("cot").getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 32768;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean routeIdentity(Object value, int maxBytes) {
        if (!(value instanceof String)) return false;
        String text = (String) value;
        return !text.trim().isEmpty()
                && text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= maxBytes
                && !text.chars().anyMatch(Character::isISOControl);
    }
}
