package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONObject;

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

    static boolean allowedOutput(String json) {
        try {
            JSONObject env = new JSONObject(json);
            String type = env.optString("msg_type");
            if ("request_watch_info".equals(type)) return env.length() == 1;
            String session = env.optString("session");
            if (!session.matches("[a-zA-Z0-9-]{1,64}")) return false;
            if ("gateway_hello".equals(type)) {
                return env.optInt("version") == 1 && (env.length() == 3
                        || (env.length() == 4 && env.optInt("gatewayBloodhoundVersion") == 1));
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
            if (PhoneRouteCatalog.TYPE.equals(type)) {
                JSONObject payload = env.optJSONObject("payload");
                return env.length() == 3 && payload != null && payload.length() == 3
                        && payload.optInt("routeVersion") == 1
                        && payload.optLong("sequence", -1) >= 0
                        && payload.optJSONArray("routes") != null
                        && payload.optJSONArray("routes").length() <= GarminRouteProtocol.MAX_ROUTES
                        && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        <= PhoneRouteCatalog.MAX_BYTES;
            }
            return "gateway_cot".equals(type) && env.length() == 3
                    && !env.optString("cot").isEmpty()
                    && env.getString("cot").getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 32768;
        } catch (Exception ignored) {
            return false;
        }
    }
}
