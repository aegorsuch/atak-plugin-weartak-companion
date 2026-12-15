package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Atomic, bounded phone route catalog and independent per-connection publication state. */
final class PhoneRouteCatalog {
    static final int MAX_BYTES = 65536;
    static final String TYPE = "phone_routes_snapshot";
    private JSONArray routes;
    private String fingerprint;
    private long revision;

    static final class Peer {
        long sequence;
        long published = -1;
    }

    void invalidate() {
        routes = null;
        fingerprint = null;
        ++revision;
    }

    void update(List<GarminRouteProtocol.Route> input) throws JSONException {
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
        if (routes == null || !value.equals(fingerprint)) {
            routes = next;
            fingerprint = value;
            ++revision;
        }
    }

    String pending(Peer peer, String session) throws JSONException {
        if (routes == null || peer.published == revision) return null;
        JSONObject payload = new JSONObject().put("routeVersion", 1)
                .put("sequence", peer.sequence).put("routes", routes);
        JSONObject envelope = new JSONObject().put("msg_type", TYPE).put("payload", payload);
        if (session != null) envelope.put("session", session);
        String json = envelope.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new IllegalArgumentException("Route catalog exceeds 65536 bytes");
        return json;
    }

    void accepted(Peer peer) {
        peer.published = revision;
        ++peer.sequence;
    }
}
