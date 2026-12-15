package com.weartak.atak.weartak_companion.plugin;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class GatewayNegotiationTest {
    private JSONObject watchInfo() throws Exception {
        return new JSONObject().put("msgType", "watch_info").put("payload", new JSONObject());
    }
    private void begin(GatewayNegotiation session, String token, long bleSession) throws Exception {
        session.waitForWatchInfo(bleSession, 0);
        assertTrue(session.beginWhenWatchReady(watchInfo(), token, bleSession, 1));
    }
    private JSONObject ack(String token, int version, boolean maps, boolean emergency, boolean chat) throws Exception {
        return new JSONObject().put("session", token).put("version", version).put("mapPosition", maps)
                .put("emergency", emergency).put("chat", chat)
                .put("uid", "watch").put("callsign", "WATCH");
    }
    @Test public void legacyReadyAndWrongOrOldAcksCannotUnlockMapTraffic() throws Exception {
        GatewayNegotiation session = new GatewayNegotiation();
        begin(session, "nonce", 7);
        assertFalse(session.accepts("nonce", 7));
        assertFalse(session.acknowledge(new JSONObject().put("msgType", "watch_info"), 7, 2));
        assertFalse(session.acknowledge(ack("old", 1, true, true, true), 7, 2));
        assertFalse(session.acknowledge(ack("nonce", 2, true, true, true), 7, 2));
        assertFalse(session.acknowledge(ack("nonce", 1, false, true, true), 7, 2));
        assertFalse(session.acknowledge(ack("nonce", 1, true, false, true), 7, 2));
        assertFalse(session.acknowledge(ack("nonce", 1, true, true, false), 7, 2));
        assertFalse(session.acknowledge(ack("nonce", 1, true, true, true), 8, 2));
        assertTrue(session.acknowledge(ack("nonce", 1, true, true, true), 7, 2));
        assertTrue(session.accepts("nonce", 7));
        assertFalse(session.accepts("nonce", 8));
        session.clear();
        assertFalse(session.accepts("nonce", 7));
        begin(session, "new", 9);
        assertFalse(session.acknowledge(ack("nonce", 1, true, true, true), 9, 2));
    }
    @Test public void oneWatchNegotiationCannotAuthorizeAnotherWatch() throws Exception {
        GatewayNegotiation a = new GatewayNegotiation(), b = new GatewayNegotiation();
        begin(a, "a", 1); begin(b, "b", 1);
        assertTrue(a.acknowledge(ack("a", 1, true, true, true), 1, 2));
        assertFalse(b.accepts("a", 1));
        assertFalse(b.acknowledge(ack("a", 1, true, true, true), 1, 2));
        assertFalse(b.accepts("b", 1));
    }
    @Test public void delayedStartupGetsItsOwnAcknowledgementWindow() throws Exception {
        GatewayNegotiation session = new GatewayNegotiation();
        session.waitForWatchInfo(7, 100);
        assertFalse(session.acknowledge(ack("nonce", 1, true, true, true), 7, 200));
        assertTrue(session.beginWhenWatchReady(watchInfo(), "nonce", 7, 9000));
        assertFalse(session.waitingForWatchInfo(7));
        assertFalse(session.timedOut(7, 10100));
        assertTrue(session.acknowledge(ack("nonce", 1, true, true, true), 7, 18999));
        assertFalse(session.timedOut(7, 19000));
    }
    @Test public void startupAndAcknowledgementEachHaveExactBoundedDeadlines() throws Exception {
        GatewayNegotiation session = new GatewayNegotiation();
        session.waitForWatchInfo(7, 100);
        assertFalse(session.timedOut(7, 10099));
        assertTrue(session.timedOut(7, 10100));
        assertFalse(session.beginWhenWatchReady(watchInfo(), "late", 7, 10100));
        session.waitForWatchInfo(8, 20000);
        assertTrue(session.beginWhenWatchReady(watchInfo(), "new", 8, 20001));
        assertFalse(session.timedOut(8, 30000));
        assertTrue(session.timedOut(8, 30001));
        assertFalse(session.acknowledge(ack("new", 1, true, true, true), 8, 30001));
    }
    @Test public void earlyOrStaleInfoCannotStartANewConnection() throws Exception {
        GatewayNegotiation session = new GatewayNegotiation();
        assertFalse(session.beginWhenWatchReady(watchInfo(), "early", 7, 0));
        session.waitForWatchInfo(8, 100);
        assertFalse(session.beginWhenWatchReady(watchInfo(), "old", 7, 101));
        assertFalse(session.timedOut(7, 20000));
        assertTrue(session.waitingForWatchInfo(8));
        assertTrue(session.beginWhenWatchReady(watchInfo(), "new", 8, 102));
        session.clear();
        assertFalse(session.beginWhenWatchReady(watchInfo(), "ended", 8, 103));
        assertFalse(session.acknowledge(ack("new", 1, true, true, true), 8, 103));
        assertFalse(session.timedOut(8, 20000));
    }
    @Test public void duplicateInfoCannotRestartOrExtendNegotiation() throws Exception {
        GatewayNegotiation session = new GatewayNegotiation();
        session.waitForWatchInfo(7, 0);
        assertTrue(session.beginWhenWatchReady(watchInfo(), "first", 7, 10));
        assertFalse(session.beginWhenWatchReady(watchInfo(), "duplicate", 7, 9000));
        assertTrue(session.timedOut(7, 10010));
        assertFalse(session.acknowledge(ack("duplicate", 1, true, true, true), 7, 10010));
    }
    @Test public void malformedOrUnrelatedInfoCannotStartHandshake() throws Exception {
        GatewayNegotiation session = new GatewayNegotiation();
        session.waitForWatchInfo(7, 0);
        assertFalse(session.beginWhenWatchReady(new JSONObject().put("msgType", "watch_info"),
                "missing-payload", 7, 1));
        assertFalse(session.beginWhenWatchReady(new JSONObject().put("msgType", "settings_changed")
                .put("payload", new JSONObject()), "wrong-type", 7, 1));
        assertTrue(session.waitingForWatchInfo(7));
        assertTrue(session.beginWhenWatchReady(watchInfo(), "valid", 7, 2));
    }
    @Test public void healthAcknowledgementsRemainValidAfterStartupDeadline() throws Exception {
        GatewayNegotiation session = new GatewayNegotiation();
        begin(session, "nonce", 7);
        assertTrue(session.acknowledge(ack("nonce", 1, true, true, true), 7, 2));
        assertTrue(session.acknowledge(ack("nonce", 1, true, true, true), 7, 50000));
        assertFalse(session.acknowledge(ack("old", 1, true, true, true), 7, 50001));
        assertFalse(session.beginWhenWatchReady(watchInfo(), "duplicate", 7, 50001));
        assertTrue(session.accepts("nonce", 7));
    }
}
