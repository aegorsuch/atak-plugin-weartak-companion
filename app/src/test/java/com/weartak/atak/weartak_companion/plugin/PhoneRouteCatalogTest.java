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

    @Test public void restorationBlocksEmptySnapshotsUntilMapIsLoaded() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        catalog.update(Collections.singletonList(route("saved", 2)));
        assertNotNull(catalog.pending(peer, "session"));
        catalog.accepted(peer);
        assertFalse(catalog.refresh(false, () -> {
            fail("Must not inspect an incompletely restored map");
            return Collections.emptyList();
        }));
        assertNull(catalog.pending(peer, "session"));
        assertTrue(catalog.refresh(true, () -> Collections.singletonList(route("saved", 2))));
        assertNull(catalog.pending(peer, "session", false));
        JSONObject safe = new JSONObject(catalog.pending(peer, "session", true));
        assertEquals(PhoneRouteCatalog.PARTIAL_TYPE, safe.getString("msg_type"));
        assertEquals("saved", safe
                .getJSONObject("payload").getJSONArray("routes").getJSONObject(0).getString("uid"));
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
        assertNotNull(catalog.pending(peer, null));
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

    @Test public void partialUpdatesRequireCapabilityAndShareSnapshotSequence() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer partial = new PhoneRouteCatalog.Peer();
        PhoneRouteCatalog.Peer legacy = new PhoneRouteCatalog.Peer();
        catalog.update(Collections.singletonList(route("old", 2)));
        assertNotNull(catalog.pending(partial, "session", true));
        catalog.accepted(partial);
        assertNotNull(catalog.pending(legacy, "legacy", false));
        catalog.accepted(legacy);

        catalog.updatePartial(Collections.singletonList(route("new", 2)));
        assertNull(catalog.pending(legacy, "legacy", false));
        JSONObject update = new JSONObject(catalog.pending(partial, "session", true));
        assertEquals(PhoneRouteCatalog.PARTIAL_TYPE, update.getString("msg_type"));
        assertEquals(1, update.getJSONObject("payload").getInt("sequence"));
        assertEquals("new", update.getJSONObject("payload").getJSONArray("routes")
                .getJSONObject(0).getString("uid"));
        catalog.accepted(partial);

        catalog.updatePartial(Collections.emptyList());
        assertNull(catalog.pending(partial, "session", true));
        catalog.updatePartial(Collections.singletonList(route("new", 2)));
        assertFalse(catalog.refresh(false, Collections::emptyList));
        assertNull(catalog.pending(partial, "session", true));
        catalog.update(Collections.singletonList(route("new", 2)));
        JSONObject complete = new JSONObject(catalog.pending(partial, "session", true));
        assertEquals(PhoneRouteCatalog.TYPE, complete.getString("msg_type"));
        assertEquals(2, complete.getJSONObject("payload").getInt("sequence"));
        assertEquals(PhoneRouteCatalog.TYPE,
                new JSONObject(catalog.pending(legacy, "legacy", false)).getString("msg_type"));
    }

    @Test public void partialCapabilityRequiresExactVersion() throws Exception {
        assertFalse(PhoneRouteCatalog.supportsPartial(null));
        assertFalse(PhoneRouteCatalog.supportsPartial(new JSONObject().put("phoneRoutePartialVersion", "1")));
        assertFalse(PhoneRouteCatalog.supportsPartial(new JSONObject().put("phoneRoutePartialVersion", 2)));
        assertTrue(PhoneRouteCatalog.supportsPartial(new JSONObject().put("phoneRoutePartialVersion", 1)));
    }

    @Test public void explicitDeletionRemovesLastPublishedRouteWithoutInferringOmissions() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        catalog.updatePartial(Collections.singletonList(route("one", 2)));
        JSONObject upsert = new JSONObject(catalog.pending(peer, "session", true, true));
        String revision = upsert.getJSONObject("payload").getJSONArray("routes")
                .getJSONObject(0).getString("revision");
        assertTrue(revision.matches("[0-9a-f]{64}"));
        catalog.accepted(peer);
        catalog.updatePartial(Collections.emptyList());
        assertNull(catalog.pending(peer, "session", true, true));
        catalog.invalidate();
        assertNull(catalog.pending(peer, "session", true, true));
        catalog.removed(peer, "unknown");
        assertNull(catalog.pending(peer, "session", true, true));
        catalog.removed(peer, "one");
        JSONObject deletion = new JSONObject(catalog.pending(peer, "session", true, true));
        assertEquals(PhoneRouteCatalog.DELETE_TYPE, deletion.getString("msg_type"));
        assertEquals("session", deletion.getString("session"));
        JSONObject payload = deletion.getJSONObject("payload");
        assertEquals(5, payload.length());
        assertEquals(1, payload.getInt("routeVersion"));
        assertEquals(1, payload.getInt("sequence"));
        assertEquals("local", payload.getString("serverId"));
        assertEquals("one", payload.getString("uid"));
        assertEquals(revision, payload.getString("revision"));
        assertTrue(GatewayPolicy.allowedOutput(deletion.toString()));
        catalog.accepted(peer);
        assertNull(catalog.pending(peer, "session", true, true));
        catalog.updatePartial(Collections.singletonList(route("two", 2)));
        assertEquals(2, new JSONObject(catalog.pending(peer, "session", true, true))
                .getJSONObject("payload").getInt("sequence"));
    }

    @Test public void deletesRetryIndependentlyAndNeverClaimUnpublishedOrLegacyRoutes() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer fast = new PhoneRouteCatalog.Peer();
        PhoneRouteCatalog.Peer slow = new PhoneRouteCatalog.Peer();
        PhoneRouteCatalog.Peer legacy = new PhoneRouteCatalog.Peer();
        catalog.updatePartial(Collections.singletonList(route("one", 2)));
        assertNotNull(catalog.pending(fast, "fast", true, true));
        catalog.accepted(fast);
        assertNotNull(catalog.pending(slow, "slow", true, true));
        JSONObject legacyFrame = new JSONObject(catalog.pending(legacy, "legacy", true, false));
        assertFalse(legacyFrame.getJSONObject("payload").getJSONArray("routes")
                .getJSONObject(0).has("revision"));
        catalog.accepted(legacy);
        catalog.updatePartial(Collections.emptyList());
        for (PhoneRouteCatalog.Peer peer : Arrays.asList(fast, slow, legacy))
            catalog.removed(peer, "one");
        assertNull(catalog.pending(slow, "slow", true, true));
        assertNull(catalog.pending(legacy, "legacy", true, false));
        PhoneRouteCatalog.Peer late = new PhoneRouteCatalog.Peer();
        catalog.removed(late, "one");
        assertNull(catalog.pending(late, "late", true, true));
        String failedWrite = catalog.pending(fast, "fast", true, true);
        assertEquals(failedWrite, catalog.pending(fast, "fast", true, true));
        assertEquals(1, fast.sequence);
        catalog.accepted(fast);
        assertEquals(2, fast.sequence);
        assertNull(catalog.pending(fast, "fast", true, true));
    }

    @Test public void acceptingOfferedFrameCannotClaimLaterCatalogRevision() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        catalog.updatePartial(Collections.singletonList(route("one", 2)));
        String original = new JSONObject(catalog.pending(peer, "session", true, true))
                .getJSONObject("payload").getJSONArray("routes").getJSONObject(0).getString("revision");
        catalog.updatePartial(Collections.singletonList(route("one", 3)));
        catalog.accepted(peer);
        JSONObject newer = new JSONObject(catalog.pending(peer, "session", true, true));
        assertEquals(3, newer.getJSONObject("payload").getJSONArray("routes")
                .getJSONObject(0).getJSONArray("points").length());
        catalog.removed(peer, "one");
        assertEquals(original, new JSONObject(catalog.pending(peer, "session", true, true))
                .getJSONObject("payload").getString("revision"));
    }

    @Test public void reappearingUidCancelsDeletionAndTracksReplacementRevision() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        catalog.updatePartial(Collections.singletonList(route("one", 2)));
        String original = new JSONObject(catalog.pending(peer, "session", true, true))
                .getJSONObject("payload").getJSONArray("routes").getJSONObject(0).getString("revision");
        catalog.accepted(peer);
        catalog.removed(peer, "one");
        catalog.discardReappearedRemovals(peer, uid -> "one".equals(uid));
        assertNull(catalog.pending(peer, "session", true, true));
        catalog.updatePartial(Collections.singletonList(route("one", 3)));
        JSONObject newer = new JSONObject(catalog.pending(peer, "session", true, true));
        String replacement = newer.getJSONObject("payload").getJSONArray("routes")
                .getJSONObject(0).getString("revision");
        assertNotEquals(original, replacement);
        catalog.accepted(peer);
        catalog.updatePartial(Collections.emptyList());
        catalog.removed(peer, "one");
        catalog.discardReappearedRemovals(peer, uid -> false);
        assertEquals(replacement, new JSONObject(catalog.pending(peer, "session", true, true))
                .getJSONObject("payload").getString("revision"));
    }

    @Test public void capabilityResetClearsOwnershipWithoutRewindingSequence() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        catalog.updatePartial(Collections.singletonList(route("one", 2)));
        assertNotNull(catalog.pending(peer, "session", true, true));
        catalog.accepted(peer);
        catalog.removed(peer, "one");
        catalog.reset(peer);
        JSONObject legacy = new JSONObject(catalog.pending(peer, "session", true, false));
        assertEquals(1, legacy.getJSONObject("payload").getInt("sequence"));
        assertFalse(legacy.getJSONObject("payload").getJSONArray("routes").getJSONObject(0).has("revision"));
        catalog.accepted(peer);
        catalog.removed(peer, "one");
        catalog.updatePartial(Collections.emptyList());
        assertNull(catalog.pending(peer, "session", true, true));
    }

    @Test public void trackedRouteLimitFailsExplicitlyWithoutLosingDeletionOwnership() throws Exception {
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        PhoneRouteCatalog.Peer peer = new PhoneRouteCatalog.Peer();
        for (int i = 0; i < 128; i++) {
            catalog.updatePartial(Collections.singletonList(route("route-" + i, 2)));
            assertNotNull(catalog.pending(peer, "session", true, true));
            catalog.accepted(peer);
        }
        catalog.updatePartial(Collections.singletonList(route("overflow", 2)));
        try {
            catalog.pending(peer, "session", true, true);
            fail("Unbounded deletion ownership accepted");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("reconnect"));
        }
        catalog.removed(peer, "route-0");
        JSONObject deletion = new JSONObject(catalog.pending(peer, "session", true, true));
        assertEquals("route-0", deletion.getJSONObject("payload").getString("uid"));
        assertEquals(128, deletion.getJSONObject("payload").getInt("sequence"));
    }

    @Test public void deletionCapabilityRequiresExactVersions() throws Exception {
        assertFalse(PhoneRouteCatalog.supportsDeletion(null));
        JSONObject capabilities = new JSONObject().put("phoneRouteDeleteVersion", 1);
        assertFalse(PhoneRouteCatalog.supportsDeletion(capabilities));
        capabilities.put("phoneRoutePartialVersion", 1);
        assertTrue(PhoneRouteCatalog.supportsDeletion(capabilities));
        for (Object invalid : new Object[]{"1", 1L, 2, true, JSONObject.NULL}) {
            capabilities.put("phoneRouteDeleteVersion", invalid);
            assertFalse(PhoneRouteCatalog.supportsDeletion(capabilities));
        }
    }

    @Test public void revisionMetadataDoesNotReduceExistingRouteByteBudget() throws Exception {
        GarminRouteProtocol.Point point = new GarminRouteProtocol.Point(40, -88,
                String.join("", Collections.nCopies(64, "P")),
                String.join("", Collections.nCopies(32, "t")));
        GarminRouteProtocol.Route large = GarminRouteProtocol.route("local", "large", "Large",
                String.join("", Collections.nCopies(80, "M")), null,
                Collections.nCopies(42, point));
        PhoneRouteCatalog catalog = new PhoneRouteCatalog();
        catalog.updatePartial(Collections.singletonList(large));
        String frame = catalog.pending(new PhoneRouteCatalog.Peer(), "session", true, true);
        JSONObject record = new JSONObject(frame).getJSONObject("payload")
                .getJSONArray("routes").getJSONObject(0);
        assertTrue(GarminRouteProtocol.utf8Length(record.toString()) > 6000);
        record.remove("revision");
        assertTrue(GarminRouteProtocol.utf8Length(record.toString()) <= 6000);
        assertTrue(GarminRouteProtocol.utf8Length(frame) <= PhoneRouteCatalog.MAX_BYTES);
    }

    @Test public void partialScanSkipsInvalidAndAmbiguousRoutesWithoutMaskingOtherFailures() {
        java.util.List<GarminRouteProtocol.Route> result = PhoneRouteCatalog.partialRoutes(
                Arrays.asList("valid", "bad", "duplicate", "duplicate"), key -> key, key -> {
                    if ("bad".equals(key)) throw new IllegalArgumentException("invalid geometry");
                    return route(key, 2);
                });
        assertEquals(1, result.size());
        assertEquals(route("valid", 2).key(), result.get(0).key());
        try {
            PhoneRouteCatalog.partialRoutes(Collections.singletonList("broken"), key -> key, key -> {
                throw new IllegalStateException("map failure");
            });
            fail("Unexpected failure was hidden");
        } catch (IllegalStateException expected) {
            assertEquals("map failure", expected.getMessage());
        }
        assertTrue(PhoneRouteCatalog.partialRoutes(Arrays.asList("valid", ""),
                key -> key, key -> route(key, 2)).isEmpty());
    }
}
