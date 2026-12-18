package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Atomic, bounded phone route catalog and independent per-connection publication state. */
final class PhoneRouteCatalog {
    static final int MAX_BYTES = 65536;
    static final String TYPE = "phone_routes_snapshot";
    static final String PARTIAL_TYPE = "phone_routes_partial";
    static final String DELETE_TYPE = "phone_route_delete";
    private static final int MAX_TRACKED_ROUTES = 128;
    private JSONArray routes;
    private Map<String, PublishedRoute> records = new LinkedHashMap<>();
    private String fingerprint;
    private boolean complete;
    private long revision;

    static final class Peer {
        long sequence;
        long published = -1;
        final Map<String, PublishedRoute> delivered = new LinkedHashMap<>();
        final Map<String, PublishedRoute> removals = new LinkedHashMap<>();
        Map<String, PublishedRoute> offeredRoutes;
        PublishedRoute offeredRemoval;
        long offeredRevision;
        boolean offeredTracking;
    }

    private static final class PublishedRoute {
        final String key, serverId, uid, revision;
        final JSONObject payload;

        PublishedRoute(GarminRouteProtocol.Route route, JSONObject payload) {
            key = route.key();
            serverId = route.serverId;
            uid = route.uid;
            this.payload = payload;
            try {
                byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(payload.toString().getBytes(StandardCharsets.UTF_8));
                StringBuilder hash = new StringBuilder(64);
                for (byte value : digest) {
                    hash.append(Character.forDigit((value >> 4) & 15, 16))
                            .append(Character.forDigit(value & 15, 16));
                }
                revision = hash.toString();
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
        }
    }

    interface Source {
        List<GarminRouteProtocol.Route> snapshot() throws JSONException;
    }

    boolean refresh(boolean restored, Source source) throws JSONException {
        if (!restored) {
            invalidate();
            return false;
        }
        updatePartial(source.snapshot());
        return true;
    }

    void invalidate() {
        routes = null;
        fingerprint = null;
        ++revision;
    }

    void update(List<GarminRouteProtocol.Route> input) throws JSONException {
        update(input, true);
    }

    void updatePartial(List<GarminRouteProtocol.Route> input) throws JSONException {
        update(input, false);
    }

    private void update(List<GarminRouteProtocol.Route> input, boolean complete) throws JSONException {
        if (input == null || input.size() > GarminRouteProtocol.MAX_ROUTES)
            throw new IllegalArgumentException("Route catalog exceeds 8 routes");
        List<GarminRouteProtocol.Route> sorted = new ArrayList<>(input);
        for (GarminRouteProtocol.Route route : sorted)
            if (route == null) throw new IllegalArgumentException("Invalid route");
        sorted.sort(Comparator.comparing(GarminRouteProtocol.Route::key));
        JSONArray next = new JSONArray();
        Map<String, PublishedRoute> nextRecords = new LinkedHashMap<>();
        Set<String> keys = new HashSet<>();
        int points = 0;
        for (GarminRouteProtocol.Route route : sorted) {
            if (!keys.add(route.key())) throw new IllegalArgumentException("Duplicate route identity");
            points += route.points.size();
            if (points > GarminRouteProtocol.MAX_TOTAL_POINTS)
                throw new IllegalArgumentException("Route catalog exceeds 128 vertices");
            JSONObject payload = new JSONObject(route.payload());
            next.put(payload);
            nextRecords.put(route.key(), new PublishedRoute(route, payload));
        }
        String value = next.toString();
        if (routes == null || !value.equals(fingerprint) || this.complete != complete) {
            routes = next;
            records = nextRecords;
            fingerprint = value;
            this.complete = complete;
            ++revision;
        }
    }

    String pending(Peer peer, String session) throws JSONException {
        return pending(peer, session, false);
    }

    String pending(Peer peer, String session, boolean partialSupported) throws JSONException {
        return pending(peer, session, partialSupported, false);
    }

    String pending(Peer peer, String session, boolean partialSupported,
            boolean deletionSupported) throws JSONException {
        peer.offeredRoutes = null;
        peer.offeredRemoval = null;
        boolean tracking = partialSupported && deletionSupported;
        if (tracking && !peer.removals.isEmpty()) {
            if (session == null || session.isEmpty())
                throw new IllegalArgumentException("Route deletion requires a session");
            PublishedRoute removal = peer.removals.values().iterator().next();
            String json = new JSONObject().put("msg_type", DELETE_TYPE).put("session", session)
                    .put("payload", new JSONObject().put("routeVersion", 1)
                            .put("sequence", peer.sequence).put("serverId", removal.serverId)
                            .put("uid", removal.uid).put("revision", removal.revision)).toString();
            peer.offeredRemoval = removal;
            return json;
        }
        if (routes == null || peer.published == revision) return null;
        if (!complete && (!partialSupported || routes.length() == 0)) return null;
        JSONArray outgoing = routes;
        if (tracking) {
            Set<String> tracked = new HashSet<>(peer.delivered.keySet());
            tracked.addAll(records.keySet());
            if (tracked.size() > MAX_TRACKED_ROUTES)
                throw new IllegalArgumentException("Route deletion tracking full; reconnect watch");
            outgoing = new JSONArray();
            for (PublishedRoute route : records.values()) {
                JSONObject record = new JSONObject(route.payload.toString()).put("revision", route.revision);
                outgoing.put(record);
            }
        }
        JSONObject payload = new JSONObject().put("routeVersion", 1)
                .put("sequence", peer.sequence).put("routes", outgoing);
        JSONObject envelope = new JSONObject().put("msg_type", complete ? TYPE : PARTIAL_TYPE)
                .put("payload", payload);
        if (session != null) envelope.put("session", session);
        String json = envelope.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new IllegalArgumentException("Route catalog exceeds 65536 bytes");
        peer.offeredRoutes = new LinkedHashMap<>(records);
        peer.offeredRevision = revision;
        peer.offeredTracking = tracking;
        return json;
    }

    static boolean supportsDeletion(JSONObject capabilities) {
        return supportsPartial(capabilities)
                && capabilities.opt("phoneRouteDeleteVersion") instanceof Integer
                && capabilities.optInt("phoneRouteDeleteVersion") == 1;
    }

    static boolean supportsPartial(JSONObject capabilities) {
        return capabilities != null && capabilities.opt("phoneRoutePartialVersion") instanceof Integer
                && capabilities.optInt("phoneRoutePartialVersion") == 1;
    }

    static <T> List<GarminRouteProtocol.Route> partialRoutes(Collection<T> items,
            Function<T, String> identity, Function<T, GarminRouteProtocol.Route> normalize) {
        Set<String> seen = new HashSet<>();
        Set<String> ambiguous = new HashSet<>();
        List<T> scanned = new ArrayList<>();
        List<String> identities = new ArrayList<>();
        for (T item : items) {
            String uid = identity.apply(item);
            if (uid == null || uid.trim().isEmpty()) return new ArrayList<>();
            scanned.add(item);
            identities.add(uid);
            if (!seen.add(uid)) ambiguous.add(uid);
        }
        Map<String, GarminRouteProtocol.Route> valid = new LinkedHashMap<>();
        int index = 0;
        for (T item : scanned) {
            String uid = identities.get(index++);
            if (ambiguous.contains(uid)) continue;
            GarminRouteProtocol.Route route;
            try {
                route = normalize.apply(item);
                if (route == null) throw new IllegalArgumentException("Invalid route");
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (!uid.equals(route.uid)) continue;
            valid.put(route.key(), route);
        }
        return new ArrayList<>(valid.values());
    }

    void removed(Peer peer, String uid) {
        for (PublishedRoute route : peer.delivered.values())
            if (route.uid.equals(uid)) peer.removals.put(route.key, route);
    }

    void discardReappearedRemovals(Peer peer, Predicate<String> present) {
        peer.removals.values().removeIf(route -> present.test(route.uid));
    }

    void reset(Peer peer) {
        peer.published = -1;
        peer.delivered.clear();
        peer.removals.clear();
        peer.offeredRoutes = null;
        peer.offeredRemoval = null;
    }

    void accepted(Peer peer) {
        if (peer.offeredRemoval != null) {
            PublishedRoute removal = peer.offeredRemoval;
            peer.removals.remove(removal.key, removal);
            peer.delivered.remove(removal.key, removal);
            peer.offeredRemoval = null;
        } else if (peer.offeredRoutes != null) {
            peer.published = peer.offeredRevision;
            if (peer.offeredTracking) peer.delivered.putAll(peer.offeredRoutes);
            for (String key : peer.offeredRoutes.keySet()) peer.removals.remove(key);
            peer.offeredRoutes = null;
        } else {
            throw new IllegalStateException("No route publication pending");
        }
        ++peer.sequence;
    }
}
