package com.weartak.atak.weartak_companion.plugin;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Durable point ownership and deletion fences; never evict a tombstone to make room. */
final class GatewayPointLedger {
    private static final int LIMIT = 2048;
    private static final int MAX_STATE_CHARS = 4 * 1024 * 1024;
    private final Map<String, Point> points = new LinkedHashMap<>();

    static final class RejectedDeletion extends IllegalArgumentException {
        RejectedDeletion(String message) { super(message); }
    }

    private static final class Point {
        final String owner, revision;
        final long time;
        String fingerprint, deletion;
        Point(String owner, long time, String revision) {
            this.owner = owner;
            this.time = time;
            this.revision = revision;
        }
    }

    GatewayPointLedger(String saved) {
        try {
            if (saved == null || saved.length() > MAX_STATE_CHARS)
                throw new IllegalArgumentException("Invalid Gateway point ledger size");
            JSONObject state = new JSONObject(saved);
            if (state.length() > LIMIT)
                throw new IllegalArgumentException("Gateway point ledger exceeds limit");
            for (java.util.Iterator<String> keys = state.keys(); keys.hasNext();) {
                String uid = keys.next();
                JSONObject entry = state.getJSONObject(uid);
                String owner = entry.getString("owner");
                long time = entry.getLong("time");
                String revision = entry.getString("revision");
                if (uid.trim().isEmpty() || owner.trim().isEmpty() || time <= 0
                        || revision.trim().isEmpty())
                    throw new IllegalArgumentException("Invalid Gateway point ownership");
                Point point = new Point(owner, time, revision);
                point.fingerprint = entry.has("fingerprint") ? entry.getString("fingerprint") : null;
                point.deletion = entry.has("deletion") ? entry.getString("deletion") : null;
                points.put(uid, point);
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("Corrupt Gateway point ledger", e);
        }
    }

    boolean contains(String uid) { return points.containsKey(uid); }
    boolean deleted(String uid) {
        Point point = points.get(uid);
        return point != null && point.deletion != null;
    }

    String begin(String uid, String owner, long time) {
        if (uid == null || uid.trim().isEmpty() || owner == null || owner.trim().isEmpty() || time <= 0)
            throw new IllegalArgumentException("Invalid Gateway point identity or time");
        Point previous = points.get(uid);
        if (previous != null) {
            if (!previous.owner.equals(owner))
                throw new IllegalArgumentException("Gateway point belongs to another watch");
            if (previous.deletion != null || time <= previous.time) return null;
        } else if (points.size() >= LIMIT) {
            throw new IllegalStateException("Gateway point ledger full");
        }
        Point point = new Point(owner, time, UUID.randomUUID().toString());
        points.put(uid, point);
        return point.revision;
    }

    boolean imported(String uid, String revision, String fingerprint) {
        Point point = points.get(uid);
        if (point == null || point.deletion != null || !point.revision.equals(revision)) return false;
        point.fingerprint = fingerprint;
        return true;
    }

    boolean matchesRevision(String uid, String revision) {
        Point point = points.get(uid);
        return point != null && point.revision.equals(revision);
    }

    boolean unchanged(String uid, String fingerprint) {
        Point point = points.get(uid);
        return point != null && fingerprint != null && fingerprint.equals(point.fingerprint);
    }

    void invalidate(String uid) {
        Point point = points.get(uid);
        if (point != null) point.fingerprint = null;
    }

    void observe(String uid, String fingerprint) {
        Point point = points.get(uid);
        if (point != null && (fingerprint == null || !fingerprint.equals(point.fingerprint)))
            point.fingerprint = null;
    }

    boolean delete(String uid, String owner, long time, String currentFingerprint, String xml) {
        Point point = points.get(uid);
        if (point == null || !point.owner.equals(owner))
            throw new RejectedDeletion("Point is not owned by sending watch");
        if (time < point.time)
            throw new RejectedDeletion("Point deletion is older than current revision");
        if (point.fingerprint == null)
            throw new RejectedDeletion("Point import is unconfirmed or no longer matches Gateway revision");
        if (currentFingerprint != null && !currentFingerprint.equals(point.fingerprint))
            throw new RejectedDeletion("Point changed since Gateway import");
        if (point.deletion != null) return false;
        if (xml == null || xml.isEmpty())
            throw new IllegalArgumentException("Missing Gateway point deletion");
        Point tombstone = new Point(owner, time, point.revision);
        tombstone.fingerprint = point.fingerprint;
        tombstone.deletion = xml;
        points.put(uid, tombstone);
        return true;
    }

    Map<String, String> deletions() {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Point> entry : points.entrySet())
            if (entry.getValue().deletion != null) result.put(entry.getKey(), entry.getValue().deletion);
        return result;
    }

    String deletion(String uid) {
        Point point = points.get(uid);
        return point == null ? null : point.deletion;
    }

    String save() {
        JSONObject state = new JSONObject();
        try {
            for (Map.Entry<String, Point> entry : points.entrySet()) {
                Point point = entry.getValue();
                JSONObject value = new JSONObject().put("owner", point.owner).put("time", point.time)
                        .put("revision", point.revision);
                if (point.fingerprint != null) value.put("fingerprint", point.fingerprint);
                if (point.deletion != null) value.put("deletion", point.deletion);
                state.put(entry.getKey(), value);
            }
        } catch (JSONException e) {
            throw new IllegalStateException("Could not encode Gateway point ledger", e);
        }
        String saved = state.toString();
        if (saved.length() > MAX_STATE_CHARS)
            throw new IllegalStateException("Gateway point ledger storage full");
        return saved;
    }
}
