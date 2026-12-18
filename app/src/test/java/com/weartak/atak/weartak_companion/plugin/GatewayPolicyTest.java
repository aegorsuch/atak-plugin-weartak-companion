package com.weartak.atak.weartak_companion.plugin;

import org.junit.Test;

import static org.junit.Assert.*;

public class GatewayPolicyTest {
    @Test public void peerPairingAndRetryStoresNeverOverwriteEachOtherOrTraditionalData() {
        assertNotEquals(GatewayPolicy.pairingPreferences("a"), GatewayPolicy.pairingPreferences("b"));
        assertNotEquals(GatewayPolicy.retryPreferences("a"), GatewayPolicy.retryPreferences("b"));
        assertNotEquals("wtk_pairing", GatewayPolicy.pairingPreferences("a"));
        assertNotEquals("wtk_traditional_reconnect_v1", GatewayPolicy.retryPreferences("a"));
        assertNotEquals(GatewayPolicy.pairingPreferences("a"), GatewayPolicy.retryPreferences("a"));
    }
    @Test public void manualAdmissionIsCappedAndDeduplicated() {
        GatewayPolicy policy = new GatewayPolicy();
        long owner = policy.start();
        long first = policy.admit("a", true, false);
        assertTrue(policy.current(owner, "a", first));
        assertEquals(-1, policy.admit("a", true, false));
        assertEquals(9, GatewayPolicy.CAP);
        for (int i = 1; i < 9; i++) assertTrue(policy.admit("peer" + i, true, false) >= 0);
        assertEquals(-1, policy.admit("tenth", true, false));
        policy.remove("a");
        assertTrue(policy.admit("tenth", true, false) >= 0);
    }

    @Test public void exactSessionNegotiationAndMapEnvelopeArePermittedButNotExtraSettings() throws Exception {
        assertTrue(GatewayPolicy.allowedOutput(GatewayPolicy.hello("token-1")));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_hello\",\"version\":1,\"session\":\"token-1\"}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_hello\",\"version\":2,\"session\":\"token-1\"}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_hello\",\"version\":1,\"session\":\"token-1\",\"settings\":{}}"));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_cot\",\"session\":\"token-1\",\"cot\":\"<event/>\"}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_cot\",\"session\":\"\",\"cot\":\"<event/>\"}"));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"phone_routes_snapshot\",\"session\":\"token-1\",\"payload\":{\"routeVersion\":1,\"sequence\":0,\"routes\":[]}}"));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"phone_routes_partial\",\"session\":\"token-1\",\"payload\":{\"routeVersion\":1,\"sequence\":0,\"routes\":[]}}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"phone_routes_snapshot\",\"session\":\"\",\"payload\":{}}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"phone_routes_snapshot\",\"session\":\"token-1\",\"payload\":{},\"settings\":{}}"));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_hello\",\"version\":1,\"session\":\"token-1\",\"gatewayBloodhoundVersion\":1}"));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_hello\",\"version\":1,\"session\":\"token-1\",\"gatewayBloodhoundVersion\":1,\"phoneRedXVersion\":1}"));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_bloodhound_state\",\"version\":1,\"session\":\"token-1\",\"payload\":{}}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_bloodhound_state\",\"version\":1,\"session\":\"token-1\",\"payload\":{},\"settings\":{}}"));
        assertTrue(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"gateway_bloodhound_result\",\"version\":1,\"session\":\"token-1\",\"commandId\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\",\"revision\":1,\"ok\":true}"));
    }

    @Test public void advertisementsNeverAutomaticallyAdmitNewPeers() {
        GatewayPolicy policy = new GatewayPolicy();
        policy.start();
        assertEquals(-1, policy.admit("new", false, false));
        assertEquals(-1, policy.admit(null, true, false));
        assertTrue(policy.admit("saved-ready-bonded", false, true) >= 0);
    }

    @Test public void stopRestartAndReadmissionRejectQueuedCallbacks() {
        GatewayPolicy policy = new GatewayPolicy();
        long owner = policy.start();
        long session = policy.admit("a", true, false);
        policy.remove("a");
        long replacement = policy.admit("a", true, false);
        assertFalse(policy.current(owner, "a", session));
        assertTrue(policy.current(owner, "a", replacement));
        policy.stop();
        assertFalse(policy.current(owner));
        assertEquals(-1, policy.admit("b", true, false));
        long newOwner = policy.start();
        long newSession = policy.admit("a", false, true);
        assertFalse(policy.current(owner, "a", replacement));
        assertTrue(policy.current(newOwner, "a", newSession));
    }

    @Test public void onlyExactStartupAndGatewayTransportMessagesCanLeavePhone() {
        assertTrue(GatewayPolicy.allowedOutput("{\"msg_type\":\"request_watch_info\"}"));
        for (String type : new String[]{"settings_request", "settings_set", "chat_received",
                "request_settings", "set_settings", "hello", "gateway_mode", "relay_status",
                "entity_sync", "emergency", "marker", "bloodhound", "marker_delete_ack"}) {
            assertFalse(type, GatewayPolicy.allowedOutput("{\"msg_type\":\"" + type + "\"}"));
        }
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"request_watch_info\",\"payload\":{\"settings\":true}}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"request_watch_info\",\"session\":\"extra\"}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"request_watch_info\",\"settings\":{}}"));
        assertFalse(GatewayPolicy.allowedOutput("{\"msgType\":\"request_watch_info\"}"));
        assertFalse(GatewayPolicy.allowedOutput("bad JSON"));
    }

    @Test public void phoneManagedProfileCannotBeUsedAsGatewayRouteSignal() {
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"set_settings\",\"payload\":{\"phoneManagedSettings\":false}}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"set_settings\",\"payload\":{\"phoneManagedSettings\":true}}"));
        assertFalse(GatewayPolicy.allowedOutput(
                "{\"msg_type\":\"request_watch_info\",\"phoneManagedSettings\":false}"));
    }

    @Test public void routeDeleteOutputRequiresExactBoundedRevisionScopedEnvelope() throws Exception {
        org.json.JSONObject hello = new org.json.JSONObject(GatewayPolicy.hello("session"));
        assertEquals(1, hello.getInt("phoneRouteDeleteVersion"));
        assertFalse(GatewayPolicy.allowedOutput(hello.put("phoneRouteDeleteVersion", "1").toString()));
        org.json.JSONObject payload = new org.json.JSONObject().put("routeVersion", 1)
                .put("sequence", 0).put("serverId", "local").put("uid", "route")
                .put("revision", String.join("", java.util.Collections.nCopies(64, "a")));
        org.json.JSONObject valid = new org.json.JSONObject().put("msg_type", "phone_route_delete")
                .put("session", "session").put("payload", payload);
        assertTrue(GatewayPolicy.allowedOutput(valid.toString()));
        Object[][] invalid = {
                {"routeVersion", "1"}, {"routeVersion", 2}, {"sequence", "0"},
                {"sequence", -1}, {"sequence", 0.5}, {"serverId", ""},
                {"serverId", "bad\u0000source"}, {"uid", 1}, {"uid", "bad\nuid"},
                {"uid", String.join("", java.util.Collections.nCopies(129, "x"))},
                {"revision", String.join("", java.util.Collections.nCopies(64, "A"))},
                {"revision", "short"}, {"settings", true}
        };
        for (Object[] field : invalid) {
            org.json.JSONObject malformed = new org.json.JSONObject(valid.toString());
            malformed.getJSONObject("payload").put((String) field[0], field[1]);
            assertFalse(field[0] + "=" + field[1], GatewayPolicy.allowedOutput(malformed.toString()));
        }
        assertFalse(GatewayPolicy.allowedOutput(new org.json.JSONObject(valid.toString())
                .put("settings", true).toString()));
        assertFalse(GatewayPolicy.allowedOutput(new org.json.JSONObject(valid.toString())
                .put("session", "").toString()));
    }
}
