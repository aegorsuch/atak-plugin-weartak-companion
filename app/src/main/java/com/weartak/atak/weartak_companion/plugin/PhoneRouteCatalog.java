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

/** Atomic, bounded phone route catalog and independent per-connection publication state. */
final class PhoneRouteCatalog {
    static final int MAX_BYTES = 65536;
    static final String TYPE = "phone_routes_snapshot";
    static final String PARTIAL_TYPE = "phone_routes_partial";
    private JSONArray routes;
    private String fingerprint;
    private boolean complete;
    private long revision;

    static final class Peer {
        long sequence;
        long published = -1;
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
        Set<String> keys = new HashSet<>();
        int points = 0;
        for (GarminRouteProtocol.Route route : sorted) {
            if (!keys.add(route.key())) throw new IllegalArgumentException("Duplicate route identity");
            points += route.points.size();
            if (points > GarminRouteProtocol.MAX_TOTAL_POINTS)
                throw new IllegalArgumentException("Route catalog exceeds 128 vertices");
            next.put(new JSONObject(route.payload()));
        }
        String value = next.toString();
        if (routes == null || !value.equals(fingerprint) || this.complete != complete) {
            routes = next;
            fingerprint = value;
            this.complete = complete;
            ++revision;
        }
    }

    String pending(Peer peer, String session) throws JSONException {
        return pending(peer, session, false);
    }

    String pending(Peer peer, String session, boolean partialSupported) throws JSONException {
        if (routes == null || peer.published == revision) return null;
        if (!complete && (!partialSupported || routes.length() == 0)) return null;
        JSONObject payload = new JSONObject().put("routeVersion", 1)
                .put("sequence", peer.sequence).put("routes", routes);
        JSONObject envelope = new JSONObject().put("msg_type", complete ? TYPE : PARTIAL_TYPE)
                .put("payload", payload);
        if (session != null) envelope.put("session", session);
        String json = envelope.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new IllegalArgumentException("Route catalog exceeds 65536 bytes");
        return json;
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

    void accepted(Peer peer) {
        peer.published = revision;
        ++peer.sequence;
    }
}
