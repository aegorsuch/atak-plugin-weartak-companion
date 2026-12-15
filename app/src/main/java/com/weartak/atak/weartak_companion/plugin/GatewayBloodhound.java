package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Main-thread coordinator for one authoritative native track and independent peers. */
final class GatewayBloodhound {
    interface Native {
        JSONObject snapshot() throws Exception;
        void start(JSONObject target) throws Exception;
        void stop(String uid) throws Exception;
        void update(JSONObject target) throws Exception;
    }

    private final Native nativePort;
    private JSONObject target;
    private String trackId;
    private long revision;
    private boolean observed;
    private Pending pending;
    private static final long CONFIRM_TIMEOUT_MS = 3000;

    static final class Peer {
        final Map<String, String> results = new LinkedHashMap<>();
        final Map<String, String> commands = new LinkedHashMap<>();
        long published = -1;
    }

    static final class Completed {
        final Peer peer;
        final String session;
        final String result;
        Completed(Peer peer, String session, String result) {
            this.peer = peer;
            this.session = session;
            this.result = result;
        }
    }

    private static final class Pending {
        final Peer peer;
        final String session, id, action, uid;
        String observationError;
        boolean disconnected;
        final long deadline;
        Pending(Peer peer, String session, String id, String action, String uid, long deadline) {
            this.peer = peer;
            this.session = session;
            this.id = id;
            this.action = action;
            this.uid = uid;
            this.deadline = deadline;
        }
    }

    GatewayBloodhound(Native nativePort) { this.nativePort = nativePort; }

    static boolean accepts(JSONObject env, String session, boolean negotiated) {
        return negotiated && session != null && env != null
                && "gateway_bloodhound_command".equals(env.optString("msgType"))
                && session.equals(env.optString("session"))
                && env.optInt("version") == 1
                && env.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4096;
    }

    void refresh() throws Exception {
        final JSONObject next;
        try {
            next = nativePort.snapshot();
            if (next != null) validateTarget(next);
        } catch (Exception e) {
            observed = false;
            throw e;
        }
        String oldUid = target == null ? null : target.getString("target_uid");
        String newUid = next == null ? null : next.getString("target_uid");
        if (!observed || !java.util.Objects.equals(oldUid, newUid)
                || (next != null && !next.toString().equals(target.toString()))) {
            if (!java.util.Objects.equals(oldUid, newUid))
                trackId = next == null ? null : UUID.randomUUID().toString();
            target = next == null ? null : new JSONObject(next.toString());
            ++revision;
        }
        observed = true;
    }

    JSONObject state(String session) throws JSONException {
        if (!observed) throw new IllegalStateException("Native Bloodhound state unavailable");
        JSONObject wireTarget = target == null ? null : toWire(target);
        return new JSONObject().put("msg_type", "gateway_bloodhound_state")
                .put("version", 1).put("session", session)
                .put("payload", new JSONObject().put("revision", revision)
                        .put("active", target != null)
                        .put("trackId", trackId == null ? JSONObject.NULL : trackId)
                        .put("target", wireTarget == null ? JSONObject.NULL : wireTarget));
    }

    boolean needsState(Peer peer) { return observed && peer.published != revision; }
    void stateAccepted(Peer peer) { peer.published = revision; }

    void nativeStopped(String uid) {
        if (target != null && uid.equals(target.optString("target_uid"))) {
            trackId = UUID.randomUUID().toString();
            ++revision;
        }
    }

    String command(Peer peer, String session, JSONObject env, long now) throws JSONException {
        String commandId = env.optString("commandId", "");
        if (!validUuid(commandId)) throw new IllegalArgumentException("Invalid command ID");
        if (pending != null && pending.peer == peer && pending.id.equals(commandId)) {
            if (!env.toString().equals(peer.commands.get(commandId)))
                throw new IllegalArgumentException("Bloodhound command ID reused");
            return null;
        }
        String old = peer.results.get(commandId);
        if (old != null) {
            if (!env.toString().equals(peer.commands.get(commandId)))
                throw new IllegalArgumentException("Bloodhound command ID reused");
            return old;
        }
        if (peer.results.size() >= 128)
            throw new IllegalStateException("Bloodhound command capacity reached; reconnect watch");
        String error = null;
        try {
            if (pending != null) throw new IllegalStateException("Bloodhound command in progress");
            refresh();
            JSONObject payload = env.getJSONObject("payload");
            Object expected = payload.opt("expectedRevision");
            if (!(expected instanceof Number) || ((Number) expected).longValue() != revision
                    || ((Number) expected).doubleValue() != revision)
                throw new IllegalArgumentException("Stale Bloodhound revision");
            String action = payload.optString("action", "");
            if ("start".equals(action)) {
                if (!payload.has("trackId") || !payload.isNull("trackId"))
                    throw new IllegalArgumentException("Start must not include a track ID");
                JSONObject requested = fromWire(payload.getJSONObject("target"));
                nativePort.update(requested);
                String observationFailure = null;
                if (target == null || !target.getString("target_uid")
                        .equals(requested.getString("target_uid"))) {
                    nativePort.start(requested);
                    try { refresh(); } catch (Exception e) {
                        observationFailure = e.getMessage() == null
                                ? "native state unavailable" : e.getMessage();
                    }
                }
                if (!observed || target == null || !target.getString("target_uid")
                        .equals(requested.getString("target_uid"))) {
                    pending = new Pending(peer, session, commandId, action,
                            requested.getString("target_uid"), now + CONFIRM_TIMEOUT_MS);
                    pending.observationError = observationFailure;
                }
            } else if ("stop".equals(action)) {
                requireTrack(payload);
                if (!payload.has("target") || !payload.isNull("target"))
                    throw new IllegalArgumentException("Stop must not include a target");
                String uid = target.getString("target_uid");
                nativePort.stop(uid);
                String observationFailure = null;
                try { refresh(); } catch (Exception e) {
                    observationFailure = e.getMessage() == null
                            ? "native state unavailable" : e.getMessage();
                }
                if (!observed || (target != null && uid.equals(target.getString("target_uid")))) {
                    pending = new Pending(peer, session, commandId, action, uid,
                            now + CONFIRM_TIMEOUT_MS);
                    pending.observationError = observationFailure;
                }
            } else if ("update".equals(action)) {
                requireTrack(payload);
                JSONObject requested = fromWire(payload.getJSONObject("target"));
                if (!requested.getString("target_uid").equals(target.getString("target_uid")))
                    throw new IllegalArgumentException("Bloodhound target mismatch");
                nativePort.update(requested);
                refresh();
            } else throw new IllegalArgumentException("Invalid Bloodhound action");
        } catch (Exception e) {
            error = e.getMessage() == null ? "Native Bloodhound operation failed" : e.getMessage();
            if (error.length() > 200) error = error.substring(0, 200);
        }
        peer.commands.put(commandId, env.toString());
        if (pending != null && pending.peer == peer && pending.id.equals(commandId)) return null;
        return result(peer, session, commandId, error);
    }

    Completed poll(long now) throws JSONException {
        if (pending == null) return null;
        Pending current = pending;
        String error = null;
        boolean confirmed = false;
        if (now >= current.deadline) {
            error = "ATAK did not confirm Bloodhound " + current.action;
            if (current.observationError != null)
                error += ": " + current.observationError.substring(0,
                        Math.min(150, current.observationError.length()));
        } else {
            try {
                refresh();
                boolean matches = target != null && current.uid.equals(target.getString("target_uid"));
                confirmed = "start".equals(current.action) ? matches : !matches;
            } catch (Exception e) {
                current.observationError = e.getMessage() == null
                        ? "native state unavailable" : e.getMessage();
                if (current.observationError.length() > 150)
                    current.observationError = current.observationError.substring(0, 150);
            }
        }
        if (!confirmed && error == null) return null;
        pending = null;
        String encoded = result(current.peer, current.session, current.id, error);
        return current.disconnected ? null : new Completed(current.peer, current.session, encoded);
    }

    void disconnected(Peer peer) {
        if (pending != null && pending.peer == peer) pending.disconnected = true;
    }

    private String result(Peer peer, String session, String commandId, String error)
            throws JSONException {
        JSONObject result = new JSONObject().put("msg_type", "gateway_bloodhound_result")
                .put("version", 1).put("session", session).put("commandId", commandId)
                .put("revision", revision).put("ok", error == null);
        if (error != null) result.put("error", error);
        String encoded = result.toString();
        peer.results.put(commandId, encoded);
        return encoded;
    }

    private void requireTrack(JSONObject payload) {
        if (target == null || trackId == null || !trackId.equals(payload.optString("trackId")))
            throw new IllegalArgumentException("Stale Bloodhound track");
    }

    private static boolean validUuid(String id) {
        return id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    }

    private static void validateTarget(JSONObject target) throws JSONException {
        String uid = target.getString("target_uid");
        double lat = target.getDouble("lat"), lon = target.getDouble("lon");
        if (uid.trim().isEmpty() || uid.length() > 256 || !Double.isFinite(lat)
                || !Double.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180
                || target.optString("target_callsign", "").length() > 256
                || (target.has("hae") && !Double.isFinite(target.getDouble("hae"))))
            throw new IllegalArgumentException("Invalid Bloodhound target");
    }

    private static JSONObject fromWire(JSONObject wire) throws JSONException {
        if (!(wire.opt("uid") instanceof String) || !(wire.opt("lat") instanceof Number)
                || !(wire.opt("lon") instanceof Number)
                || (wire.has("callsign") && !(wire.opt("callsign") instanceof String))
                || (wire.has("hae") && !wire.isNull("hae") && !(wire.opt("hae") instanceof Number)))
            throw new IllegalArgumentException("Invalid Bloodhound target fields");
        JSONObject result = new JSONObject().put("target_uid", wire.getString("uid"))
                .put("target_callsign", wire.optString("callsign", ""))
                .put("lat", wire.getDouble("lat")).put("lon", wire.getDouble("lon"));
        if (wire.has("hae") && !wire.isNull("hae")) result.put("hae", wire.getDouble("hae"));
        validateTarget(result);
        return result;
    }

    private static JSONObject toWire(JSONObject nativeTarget) throws JSONException {
        JSONObject result = new JSONObject().put("uid", nativeTarget.getString("target_uid"))
                .put("callsign", nativeTarget.optString("target_callsign", ""))
                .put("lat", nativeTarget.getDouble("lat")).put("lon", nativeTarget.getDouble("lon"));
        if (nativeTarget.has("hae")) result.put("hae", nativeTarget.getDouble("hae"));
        return result;
    }
}
