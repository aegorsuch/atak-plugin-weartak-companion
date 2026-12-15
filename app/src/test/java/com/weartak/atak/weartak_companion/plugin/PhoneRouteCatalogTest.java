package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

public class PhoneRouteCatalogTest {
    private GarminRouteProtocol.Route route(String uid, int count) {
        java.util.List<GarminRouteProtocol.Point> points = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++)
            points.add(new GarminRouteProtocol.Point(40 + i * 0.001, -88, "P" + i, "b-m-p-w"));
        return GarminRouteProtocol.route("local", uid, "Route " + uid, null, null, points);
    }

    @Test public void independentPeersRetryLatestAndLateJoin() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer slow = new PhoneRouteCatalog.Peer();
        PhoneRouteCatalog.Peer fast = new PhoneRouteCatalog.Peer();
        catalog.update(Collections.singletonList(route("one", 2)));
        JSONObject first = new JSONObject(catalog.pending(fast, "fast"));
        assertEquals(0, first.getJSONObject("payload").getInt("sequence"));
        assertEquals("fast", first.getString("session"));
        catalog.accepted(fast);
        assertNull(catalog.pending(fast, "fast"));
        catalog.update(Collections.singletonList(route("two", 2)));
        JSONObject fastUpdate = new JSONObject(catalog.pending(fast, "fast"));
        JSONObject slowUpdate = new JSONObject(catalog.pending(slow, "slow"));
        assertEquals(1, fastUpdate.getJSONObject("payload").getInt("sequence"));
        assertEquals(0, slowUpdate.getJSONObject("payload").getInt("sequence"));
        assertEquals("two", slowUpdate.getJSONObject("payload").getJSONArray("routes")
                .getJSONObject(0).getString("uid"));
        catalog.accepted(fast);
        catalog.update(Collections.emptyList());
        assertEquals(0, new JSONObject(catalog.pending(fast, "fast"))
                .getJSONObject("payload").getJSONArray("routes").length());
        PhoneRouteCatalog.Peer reconnected = new PhoneRouteCatalog.Peer();
        assertEquals(0, new JSONObject(catalog.pending(reconnected, null))
                .getJSONObject("payload").getInt("sequence"));
    }

    @Test public void rejectedCatalogDoesNotProducePartialSnapshot() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        catalog.update(Collections.singletonList(route("one", 2)));
        catalog.accepted(peer);
        try {
            catalog.update(Arrays.asList(route("one", 2), route("one", 2)));
            fail("duplicate route accepted");
        } catch (IllegalArgumentException expected) {
            catalog.invalidate();
        }
        assertNull(catalog.pending(peer, null));
        try {
            catalog.update(Arrays.asList(route("one", 64), route("two", 64), route("three", 2)));
            fail("oversized aggregate accepted");
        } catch (IllegalArgumentException expected) {
            catalog.invalidate();
        }
        assertNull(catalog.pending(peer, null));
        catalog.update(Collections.singletonList(route("one", 2)));
        assertEquals(1, new JSONObject(catalog.pending(peer, null))
                .getJSONObject("payload").getInt("sequence"));
    }

    @Test public void snapshotPreservesVertexOrderAndDoesNotExceedRouteLimit() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        catalog.update(Collections.singletonList(route("one", 3)));
        JSONObject entry = new JSONObject(catalog.pending(peer, "token"))
                .getJSONObject("payload").getJSONArray("routes").getJSONObject(0);
        assertEquals("Route one", entry.getString("name"));
        assertEquals("P0", entry.getJSONArray("points").getJSONObject(0).getString("name"));
        assertEquals("P2", entry.getJSONArray("points").getJSONObject(2).getString("name"));
        java.util.List<GarminRouteProtocol.Route> many = new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) many.add(route("route" + i, 2));
        try {
            catalog.update(many);
            fail("oversized catalog accepted");
        } catch (IllegalArgumentException expected) {
            catalog.invalidate();
        }
        assertNull(catalog.pending(peer, "token"));
    }

    @Test public void serializedContractMatchesSharedFixture() throws Exception {
        GarminRouteProtocol.Route route = GarminRouteProtocol.route("local", "route-1",
                "Route one", null, null, Arrays.asList(
                        new GarminRouteProtocol.Point(40.0, -88.0, "Start", "b-m-p-w"),
                        new GarminRouteProtocol.Point(40.01, -88.01, "Finish")));
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        catalog.update(Collections.singletonList(route));
        JSONObject actual = new JSONObject(catalog.pending(new PhoneRouteCatalog.Peer(),
                "12345678-1234-1234-1234-123456789abc"));
        JSONObject expected = new JSONObject("{\"msg_type\":\"phone_routes_snapshot\","
                + "\"session\":\"12345678-1234-1234-1234-123456789abc\","
                + "\"payload\":{\"routeVersion\":1,\"sequence\":0,\"routes\":[{"
                + "\"routeVersion\":1,\"serverId\":\"local\",\"uid\":\"route-1\","
                + "\"name\":\"Route one\",\"points\":[{\"lat\":40.0,\"lon\":-88.0,"
                + "\"name\":\"Start\",\"type\":\"b-m-p-w\"},{\"lat\":40.01,"
                + "\"lon\":-88.01,\"name\":\"Finish\"}]}]}}");
        assertTrue(expected.similar(actual));
    }
}
