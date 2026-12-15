package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class GatewayBloodhoundTest {
    private static final String A = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String B = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    private static final class Native implements GatewayBloodhound.Native {
        JSONObject current;
        boolean available = true;
        boolean delayed;
        boolean unavailableAfterStart;
        JSONObject delayedTarget;
        int starts;
        @Override public JSONObject snapshot() {
            if (!available) throw new IllegalStateException("unavailable");
            return current;
        }
        @Override public void start(JSONObject target) {
            starts++;
            if (delayed) delayedTarget = target; else current = target;
            if (unavailableAfterStart) available = false;
        }
        @Override public void stop(String uid) { if (!delayed) current = null; }
        @Override public void update(JSONObject target) throws Exception {
            if (current != null && (!current.getString("target_uid").equals(target.getString("target_uid"))
                    || current.getDouble("lat") != target.getDouble("lat")))
                throw new IllegalArgumentException("ATAK owns target");
        }
    }

    private static JSONObject target(String uid, double lat) throws Exception {
        return new JSONObject().put("uid", uid).put("callsign", "Target")
                .put("lat", lat).put("lon", -88);
    }
    private static JSONObject command(String id, String action, long revision,
            String track, JSONObject target) throws Exception {
        return new JSONObject().put("commandId", id).put("payload", new JSONObject()
                .put("action", action).put("expectedRevision", revision)
                .put("trackId", track == null ? JSONObject.NULL : track)
                .put("target", target == null ? JSONObject.NULL : target));
    }

    @Test public void sharedStateCasAndPerPeerDeduplication() throws Exception {
        Native nativePort = new Native();
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer a = new GatewayBloodhound.Peer(), b = new GatewayBloodhound.Peer();
        sync.refresh();
        JSONObject initial = sync.state("session-a").getJSONObject("payload");
        long rev = initial.getLong("revision");
        assertFalse(initial.getBoolean("active"));
        JSONObject start = command(A, "start", rev, null, target("one", 40));
        String result = sync.command(a, "session-a", start, 0);
        assertTrue(new JSONObject(result).getBoolean("ok"));
        assertEquals(result, sync.command(a, "session-a", start, 0));
        assertEquals(1, nativePort.starts);
        JSONObject state = sync.state("session-b").getJSONObject("payload");
        String track = state.getString("trackId");
        assertEquals("one", state.getJSONObject("target").getString("uid"));
        assertTrue(sync.needsState(b));
        sync.stateAccepted(b);
        assertFalse(sync.needsState(b));
        assertFalse(new JSONObject(sync.command(b, "session-b",
                command(B, "stop", rev, track, null), 0)).getBoolean("ok"));
        assertEquals("one", nativePort.current.getString("target_uid"));
        long current = state.getLong("revision");
        assertTrue(new JSONObject(sync.command(b, "session-b",
                command(A, "stop", current, track, null), 0)).getBoolean("ok"));
        assertTrue(sync.needsState(b));
        assertFalse(sync.state("session-a").getJSONObject("payload").getBoolean("active"));
    }

    @Test public void staleTrackAndUnavailableNativeStateNeverPublishFalseInactive() throws Exception {
        Native nativePort = new Native();
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer peer = new GatewayBloodhound.Peer();
        sync.refresh();
        long rev = sync.state("s").getJSONObject("payload").getLong("revision");
        assertTrue(new JSONObject(sync.command(peer, "s",
                command(A, "start", rev, null, target("one", 40)), 0)).getBoolean("ok"));
        JSONObject state = sync.state("s").getJSONObject("payload");
        assertFalse(new JSONObject(sync.command(peer, "s", command(B, "update",
                state.getLong("revision"), state.getString("trackId"), target("one", 41)), 0))
                .getBoolean("ok"));
        nativePort.available = false;
        try { sync.refresh(); fail("unavailable native state accepted"); }
        catch (IllegalStateException expected) { }
        assertFalse(sync.needsState(new GatewayBloodhound.Peer()));
        try { sync.state("s"); fail("stale state published"); }
        catch (IllegalStateException expected) { }
    }

    @Test public void restartedSameTargetRetiresOldTrackAndNewPeerGetsSnapshot() throws Exception {
        Native nativePort = new Native();
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer a = new GatewayBloodhound.Peer();
        sync.refresh();
        long rev = sync.state("a").getJSONObject("payload").getLong("revision");
        sync.command(a, "a", command(A, "start", rev, null, target("one", 40)), 0);
        JSONObject before = sync.state("a").getJSONObject("payload");
        String oldTrack = before.getString("trackId");
        sync.nativeStopped("one");
        sync.refresh();
        JSONObject after = sync.state("b").getJSONObject("payload");
        assertNotEquals(oldTrack, after.getString("trackId"));
        GatewayBloodhound.Peer joined = new GatewayBloodhound.Peer();
        assertTrue(sync.needsState(joined));
        assertFalse(new JSONObject(sync.command(joined, "b", command(B, "stop",
                after.getLong("revision"), oldTrack, null), 0)).getBoolean("ok"));
        assertNotNull(nativePort.current);
    }

    @Test public void startingAlreadyTrackedTargetNeverTogglesItOff() throws Exception {
        Native nativePort = new Native();
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer a = new GatewayBloodhound.Peer();
        sync.refresh();
        long rev = sync.state("a").getJSONObject("payload").getLong("revision");
        sync.command(a, "a", command(A, "start", rev, null, target("one", 40)), 0);
        JSONObject current = sync.state("a").getJSONObject("payload");
        assertTrue(new JSONObject(sync.command(a, "a", command(B, "start",
                current.getLong("revision"), null, target("one", 40)), 0)).getBoolean("ok"));
        assertEquals(1, nativePort.starts);
        assertEquals(current.getString("trackId"),
                sync.state("a").getJSONObject("payload").getString("trackId"));
    }

    @Test public void delayedConfirmationCompetingCommandsAndTimeout() throws Exception {
        Native nativePort = new Native();
        nativePort.delayed = true;
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer a = new GatewayBloodhound.Peer(), b = new GatewayBloodhound.Peer();
        sync.refresh();
        long rev = sync.state("a").getJSONObject("payload").getLong("revision");
        JSONObject start = command(A, "start", rev, null, target("one", 40));
        assertNull(sync.command(a, "a", start, 100));
        assertNull(sync.command(a, "a", start, 200));
        assertFalse(new JSONObject(sync.command(b, "b",
                command(B, "start", rev, null, target("two", 41)), 200)).getBoolean("ok"));
        assertNull(sync.poll(500));
        nativePort.current = nativePort.delayedTarget;
        GatewayBloodhound.Completed done = sync.poll(600);
        assertSame(a, done.peer);
        assertEquals("a", done.session);
        assertTrue(new JSONObject(done.result).getBoolean("ok"));
        assertEquals(done.result, sync.command(a, "a", start, 700));
        JSONObject state = sync.state("a").getJSONObject("payload");
        JSONObject stop = command(B, "stop", state.getLong("revision"), state.getString("trackId"), null);
        assertNull(sync.command(a, "a", stop, 1000));
        assertNull(sync.poll(3999));
        GatewayBloodhound.Completed timeout = sync.poll(4000);
        assertFalse(new JSONObject(timeout.result).getBoolean("ok"));
        assertTrue(GatewayPolicy.allowedOutput(timeout.result));
        nativePort.current = null;
        sync.refresh();
        assertFalse(sync.state("a").getJSONObject("payload").getBoolean("active"));
        assertEquals(timeout.result, sync.command(a, "a", stop, 4100));
    }

    @Test public void disconnectedPendingCommandCannotReplyToReplacementSession() throws Exception {
        Native nativePort = new Native();
        nativePort.delayed = true;
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer old = new GatewayBloodhound.Peer();
        sync.refresh();
        long rev = sync.state("old").getJSONObject("payload").getLong("revision");
        assertNull(sync.command(old, "old", command(A, "start", rev, null, target("one", 40)), 0));
        sync.disconnected(old);
        GatewayBloodhound.Peer replacement = new GatewayBloodhound.Peer();
        assertFalse(new JSONObject(sync.command(replacement, "new",
                command(B, "start", rev, null, target("two", 41)), 50)).getBoolean("ok"));
        nativePort.current = nativePort.delayedTarget;
        assertNull(sync.poll(100));
        sync.refresh();
        assertTrue(sync.needsState(replacement));
        assertTrue(sync.state("new").getJSONObject("payload").getBoolean("active"));
    }

    @Test public void transientNativeObservationFailureWaitsForConfirmation() throws Exception {
        Native nativePort = new Native();
        nativePort.unavailableAfterStart = true;
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer peer = new GatewayBloodhound.Peer();
        sync.refresh();
        long rev = sync.state("a").getJSONObject("payload").getLong("revision");
        assertNull(sync.command(peer, "a", command(A, "start", rev, null, target("one", 40)), 0));
        assertNull(sync.poll(100));
        nativePort.available = true;
        assertTrue(new JSONObject(sync.poll(200).result).getBoolean("ok"));
    }

    @Test public void exactWatchCommandHasSessionFenceAndParsesOnPhone() throws Exception {
        String text = "{\"msgType\":\"gateway_bloodhound_command\",\"version\":1,"
                + "\"session\":\"gateway-1\",\"commandId\":\"00000000-0000-0000-0000-000000000001\","
                + "\"payload\":{\"action\":\"start\",\"expectedRevision\":4,\"trackId\":null,"
                + "\"target\":{\"uid\":\"target-1\",\"callsign\":\"Target\",\"lat\":38.0,"
                + "\"lon\":-77.0,\"hae\":0.0}}}";
        JSONObject input = new JSONObject(text);
        assertTrue(GatewayBloodhound.accepts(input, "gateway-1", true));
        assertFalse(GatewayBloodhound.accepts(input, "old-session", true));
        assertFalse(GatewayBloodhound.accepts(input, null, true));
        assertFalse(GatewayBloodhound.accepts(input, "gateway-1", false));
        JSONObject missing = new JSONObject(text);
        missing.remove("session");
        assertFalse(GatewayBloodhound.accepts(missing, "gateway-1", true));
        Native nativePort = new Native();
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        sync.refresh();
        for (int i = 0; i < 3; i++) {
            nativePort.available = false;
            try { sync.refresh(); fail("expected observation failure"); }
            catch (IllegalStateException expected) { }
            nativePort.available = true;
            sync.refresh();
        }
        JSONObject result = new JSONObject(sync.command(new GatewayBloodhound.Peer(),
                "gateway-1", input, 0));
        assertTrue(result.getBoolean("ok"));
        assertEquals("target-1", sync.state("gateway-1").getJSONObject("payload")
                .getJSONObject("target").getString("uid"));
    }

    @Test public void timedOutCommandNeverAcknowledgesLateNativeChangeAfterNewCommand() throws Exception {
        Native nativePort = new Native();
        nativePort.delayed = true;
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        GatewayBloodhound.Peer a = new GatewayBloodhound.Peer(), b = new GatewayBloodhound.Peer();
        sync.refresh();
        long rev = sync.state("a").getJSONObject("payload").getLong("revision");
        JSONObject first = command(A, "start", rev, null, target("one", 40));
        assertNull(sync.command(a, "a", first, 0));
        JSONObject late = nativePort.delayedTarget;
        String timedOut = sync.poll(3000).result;
        assertFalse(new JSONObject(timedOut).getBoolean("ok"));
        nativePort.delayed = false;
        assertTrue(new JSONObject(sync.command(b, "b",
                command(B, "start", rev, null, target("two", 41)), 3100)).getBoolean("ok"));
        nativePort.current = late;
        sync.refresh();
        assertEquals("one", sync.state("b").getJSONObject("payload")
                .getJSONObject("target").getString("uid"));
        assertNull(sync.poll(3200));
        assertEquals(timedOut, sync.command(a, "a", first, 3300));
    }

    @Test public void exactWatchStopRejectsUnrelatedTrack() throws Exception {
        JSONObject input = new JSONObject("{\"msgType\":\"gateway_bloodhound_command\","
                + "\"version\":1,\"session\":\"gateway-1\","
                + "\"commandId\":\"00000000-0000-0000-0000-000000000001\","
                + "\"payload\":{\"action\":\"stop\",\"expectedRevision\":3,"
                + "\"trackId\":\"00000000-0000-0000-0000-000000000010\",\"target\":null}}");
        assertTrue(GatewayBloodhound.accepts(input, "gateway-1", true));
        Native nativePort = new Native();
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        sync.refresh();
        nativePort.current = new JSONObject().put("target_uid", "target-1")
                .put("target_callsign", "Target").put("lat", 38.0).put("lon", -77.0);
        sync.refresh();
        nativePort.current.put("target_callsign", "Renamed");
        sync.refresh();
        JSONObject result = new JSONObject(sync.command(new GatewayBloodhound.Peer(),
                "gateway-1", input, 0));
        assertFalse(result.getBoolean("ok"));
        assertEquals("Stale Bloodhound track", result.getString("error"));
        assertNotNull(nativePort.current);
    }

    @Test public void watchStopForCurrentTrackWaitsForNativeConfirmation() throws Exception {
        JSONObject input = new JSONObject("{\"msgType\":\"gateway_bloodhound_command\","
                + "\"version\":1,\"session\":\"gateway-1\","
                + "\"commandId\":\"00000000-0000-0000-0000-000000000001\","
                + "\"payload\":{\"action\":\"stop\",\"expectedRevision\":3,"
                + "\"trackId\":\"00000000-0000-0000-0000-000000000010\",\"target\":null}}");
        Native nativePort = new Native();
        GatewayBloodhound sync = new GatewayBloodhound(nativePort);
        sync.refresh();
        nativePort.current = new JSONObject().put("target_uid", "target-1")
                .put("target_callsign", "Target").put("lat", 38.0).put("lon", -77.0);
        sync.refresh();
        nativePort.current.put("target_callsign", "Renamed");
        sync.refresh();
        JSONObject active = sync.state("gateway-1").getJSONObject("payload");
        assertEquals(3, active.getInt("revision"));
        input.getJSONObject("payload").put("trackId", active.getString("trackId"));
        assertTrue(GatewayBloodhound.accepts(input, "gateway-1", true));
        nativePort.delayed = true;
        GatewayBloodhound.Peer peer = new GatewayBloodhound.Peer();
        assertNull(sync.command(peer, "gateway-1", input, 100));
        assertNull(sync.poll(200));
        nativePort.current = null;
        GatewayBloodhound.Completed done = sync.poll(300);
        assertSame(peer, done.peer);
        assertTrue(new JSONObject(done.result).getBoolean("ok"));
        assertTrue(GatewayPolicy.allowedOutput(done.result));
        assertFalse(sync.state("gateway-1").getJSONObject("payload").getBoolean("active"));
    }
}
