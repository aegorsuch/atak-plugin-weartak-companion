package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class PhoneRedXTest {
    @Test public void latestStateRetriesIndependentlyAndReconnectsWithSnapshot() throws Exception {
        PhoneRedX state = new PhoneRedX();
        PhoneRedX.Peer a = new PhoneRedX.Peer();
        PhoneRedX.Peer b = new PhoneRedX.Peer();
        JSONObject off = new JSONObject(state.pending(a, "session-a", 0));
        assertTrue(GatewayPolicy.allowedOutput(off.toString()));
        assertTrue(new JSONObject("{\"msg_type\":\"phone_red_x_state\",\"session\":\"session-a\","
                + "\"payload\":{\"version\":1,\"sequence\":0,\"visible\":false}}").similar(off));
        assertFalse(off.getJSONObject("payload").getBoolean("visible"));
        state.accepted(a, 0);
        state.update(true, 38.5, -77.2);
        JSONObject moved = new JSONObject(state.pending(a, "session-a", 1));
        assertTrue(GatewayPolicy.allowedOutput(moved.toString()));
        assertTrue(new JSONObject("{\"msg_type\":\"phone_red_x_state\",\"session\":\"session-a\","
                + "\"payload\":{\"version\":1,\"sequence\":1,\"visible\":true,"
                + "\"lat\":38.5,\"lon\":-77.2}}").similar(moved));
        assertEquals(1, moved.getJSONObject("payload").getLong("sequence"));
        assertEquals(38.5, moved.getJSONObject("payload").getDouble("lat"), 0);
        assertEquals(0, new JSONObject(state.pending(b, "session-b", 1))
                .getJSONObject("payload").getLong("sequence"));
        assertEquals(moved.toString(), state.pending(a, "session-a", 1));
        state.accepted(a, 1);
        assertNull(state.pending(a, "session-a", 1));
        state.update(false, 0, 0);
        JSONObject hidden = new JSONObject(state.pending(a, "session-a", 2)).getJSONObject("payload");
        assertFalse(hidden.getBoolean("visible"));
        assertFalse(hidden.has("lat"));
        assertEquals(0, new JSONObject(state.pending(new PhoneRedX.Peer(), "new-session", 2))
                .getJSONObject("payload").getLong("sequence"));
    }

    @Test public void invalidCoordinatesCannotReplaceValidState() throws Exception {
        PhoneRedX state = new PhoneRedX();
        state.update(true, 40, -80);
        try {
            state.update(true, Double.NaN, 0);
            fail("Invalid point accepted");
        } catch (IllegalArgumentException expected) {
            assertEquals(40, new JSONObject(state.pending(new PhoneRedX.Peer(), "s", 0))
                    .getJSONObject("payload").getDouble("lat"), 0);
        }
    }

    @Test public void refreshesUnchangedSnapshotAfterQueueLossForEachPeer() throws Exception {
        PhoneRedX state = new PhoneRedX();
        PhoneRedX.Peer a = new PhoneRedX.Peer();
        PhoneRedX.Peer b = new PhoneRedX.Peer();
        state.update(true, 40, -80);
        state.accepted(a, 100);
        state.accepted(b, 200);

        assertNull(state.pending(a, "a", 10099));
        JSONObject retried = new JSONObject(state.pending(a, "a", 10100));
        assertEquals(1, retried.getJSONObject("payload").getLong("sequence"));
        assertEquals(40, retried.getJSONObject("payload").getDouble("lat"), 0);
        assertNull(state.pending(b, "b", 10100));
        assertNotNull(state.pending(b, "b", 10200));

        state.update(false, 0, 0);
        assertFalse(new JSONObject(state.pending(a, "a", 10101))
                .getJSONObject("payload").getBoolean("visible"));
    }

    @Test public void outputPolicyRejectsMalformedRedXFrames() {
        String prefix = "{\"msg_type\":\"phone_red_x_state\",\"session\":\"s\",\"payload\":";
        for (String payload : new String[]{
                "{\"version\":1,\"sequence\":1.5,\"visible\":false}",
                "{\"version\":1,\"sequence\":0,\"visible\":true,\"lat\":91,\"lon\":0}",
                "{\"version\":1,\"sequence\":0,\"visible\":false,\"lat\":0}",
                "{\"version\":1,\"sequence\":0,\"visible\":true,\"lat\":0}",
                "{\"version\":1,\"sequence\":0,\"visible\":\"true\"}"}) {
            assertFalse(payload, GatewayPolicy.allowedOutput(prefix + payload + "}"));
        }
    }

    @Test public void traditionalCapabilityRequiresAnExactVersionAndSession() throws Exception {
        String token = "12345678-1234-1234-1234-123456789abc";
        assertNull(PhoneRedX.traditionalSession(null));
        assertNull(PhoneRedX.traditionalSession(new JSONObject()));
        assertNull(PhoneRedX.traditionalSession(new JSONObject().put("phoneRedXVersion", 1)
                .put("phoneRedXSession", "invalid")));
        assertNull(PhoneRedX.traditionalSession(new JSONObject().put("phoneRedXVersion", "1")
                .put("phoneRedXSession", token)));
        assertEquals(token, PhoneRedX.traditionalSession(new JSONObject()
                .put("phoneRedXVersion", 1).put("phoneRedXSession", token)));
    }
}
