package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.zip.DeflaterOutputStream;

import static org.junit.Assert.*;

public class WatchDittoPdlProtocolTest {
    private static String pdl() throws Exception {
        String json = "{\"v\":2,\"it\":\"SK\",\"a\":\"test-app\",\"s\":\"test-key\","
                + "\"t\":\"test-token\",\"e\":2000}";
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (DeflaterOutputStream zip = new DeflaterOutputStream(output)) {
            zip.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(output.toByteArray());
    }

    @Test public void requiresExplicitWatchCapability() throws Exception {
        assertFalse(WatchDittoPdlProtocol.supported(new JSONObject()));
        assertFalse(WatchDittoPdlProtocol.supported(new JSONObject()
                .put("payload", new JSONObject().put("caps", new JSONArray().put("other")))));
        assertTrue(WatchDittoPdlProtocol.supported(new JSONObject()
                .put("payload", new JSONObject().put("caps",
                        new JSONArray().put(WatchDittoPdlProtocol.CAPABILITY)))));
    }

    @Test public void customRequestAndCorrelatedSuccess() throws Exception {
        WatchDittoPdlProtocol protocol = new WatchDittoPdlProtocol();
        String secret = pdl();
        JSONObject request = protocol.begin(secret, 1000, 100);
        assertEquals("ditto_pdl_set", request.getString("msgType"));
        JSONObject payload = request.getJSONObject("payload");
        String id = payload.getString("requestId");
        assertEquals(id, UUID.fromString(id).toString());
        assertEquals("custom", payload.getString("source"));
        assertEquals(secret, payload.getString("pdl"));
        assertTrue(protocol.pending());
        assertNull(protocol.acknowledge(new JSONObject().put("requestId", UUID.randomUUID().toString())
                .put("ok", true).put("saved", true).put("result", "applied")
                .put("source", "custom"), 200));
        assertNull(protocol.acknowledge(new JSONObject().put("requestId", id)
                .put("ok", true).put("saved", false).put("result", "applied")
                .put("source", "custom"), 200));
        assertEquals("Watch PDL applied.", protocol.acknowledge(new JSONObject()
                .put("requestId", id).put("ok", true).put("saved", true)
                .put("result", "applied").put("source", "custom"), 200));
        assertFalse(protocol.pending());
    }

    @Test public void rejectionAndFailedApplyDoNotReportSuccessOrEchoWatchText() throws Exception {
        for (boolean saved : new boolean[]{true, false}) {
            WatchDittoPdlProtocol protocol = new WatchDittoPdlProtocol();
            String id = protocol.begin(pdl(), 1000, 100).getJSONObject("payload").getString("requestId");
            String result = protocol.acknowledge(new JSONObject().put("requestId", id)
                    .put("ok", false).put("result", "failed").put("saved", saved)
                    .put("error", "apply_failed"), 200);
            assertNotNull(result);
            assertTrue(result.contains(saved ? "saved" : "could not save"));
            assertFalse(protocol.pending());
        }
        WatchDittoPdlProtocol protocol = new WatchDittoPdlProtocol();
        String id = protocol.begin(pdl(), 1000, 100).getJSONObject("payload").getString("requestId");
        assertEquals("Watch rejected the PDL request.", protocol.acknowledge(new JSONObject()
                .put("requestId", id).put("ok", false).put("saved", false)
                .put("result", "rejected").put("error", "sensitive-watch-text"), 200));
    }

    @Test public void timeoutAndDisconnectInvalidateLateAcknowledgments() throws Exception {
        WatchDittoPdlProtocol protocol = new WatchDittoPdlProtocol();
        String id = protocol.begin(pdl(), 1000, 100).getJSONObject("payload").getString("requestId");
        assertNull(protocol.timeout(100 + WatchDittoPdlProtocol.TIMEOUT_MILLIS - 1));
        assertTrue(protocol.timeout(100 + WatchDittoPdlProtocol.TIMEOUT_MILLIS).contains("unknown"));
        assertNull(protocol.acknowledge(new JSONObject().put("requestId", id)
                .put("ok", true).put("saved", true).put("result", "applied")
                .put("source", "custom"), 200));
        protocol.begin(pdl(), 1000, 200);
        protocol.clear();
        assertFalse(protocol.pending());
    }

    @Test public void savedPendingIsNotReportedAsActive() throws Exception {
        WatchDittoPdlProtocol protocol = new WatchDittoPdlProtocol();
        String id = protocol.begin(pdl(), 1000, 100).getJSONObject("payload").getString("requestId");
        assertEquals("Watch PDL saved; activates when Ditto runs.",
                protocol.acknowledge(new JSONObject().put("requestId", id)
                        .put("ok", true).put("saved", true)
                        .put("result", "saved_pending").put("source", "custom"), 200));
        assertFalse(protocol.pending());
    }

    @Test public void unknownAndUnavailableAreExplicitWithoutAssumingChanges() throws Exception {
        WatchDittoPdlProtocol protocol = new WatchDittoPdlProtocol();
        String id = protocol.begin(pdl(), 1000, 100).getJSONObject("payload").getString("requestId");
        assertNull(protocol.acknowledge(new JSONObject().put("requestId", id)
                .put("ok", false).put("result", "unknown").put("error", "apply_unknown")
                .put("saved", true), 200));
        assertEquals("Watch PDL outcome is unknown. Check the watch before retrying.",
                protocol.acknowledge(new JSONObject().put("requestId", id)
                        .put("ok", false).put("result", "unknown")
                        .put("error", "apply_unknown"), 200));
        id = protocol.begin(pdl(), 1000, 300).getJSONObject("payload").getString("requestId");
        assertEquals("Watch Ditto PDL control is unavailable.",
                protocol.acknowledge(new JSONObject().put("requestId", id)
                        .put("ok", false).put("saved", false).put("result", "rejected")
                        .put("error", "unavailable"), 400));
    }

    @Test public void invalidOrExpiredPdlIsNeverQueuedOrExposed() throws Exception {
        WatchDittoPdlProtocol protocol = new WatchDittoPdlProtocol();
        for (String invalid : new String[]{"", "sensitive!invalid", pdl()}) {
            try {
                protocol.begin(invalid, 2000, 0);
                fail("Expected invalid PDL");
            } catch (IllegalArgumentException error) {
                if (!invalid.isEmpty()) assertFalse(error.toString().contains(invalid));
                assertFalse(protocol.pending());
            }
        }
    }
}
