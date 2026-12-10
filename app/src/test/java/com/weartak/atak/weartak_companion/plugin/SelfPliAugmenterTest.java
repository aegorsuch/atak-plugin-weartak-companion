package com.weartak.atak.weartak_companion.plugin;

import org.junit.Test;
import org.json.JSONObject;

import java.time.Instant;

import static com.weartak.atak.weartak_companion.plugin.WatchSelfStatusTest.snapshot;
import static com.weartak.atak.weartak_companion.plugin.WatchSelfStatusTest.lace;
import static org.junit.Assert.*;

public class SelfPliAugmenterTest {
    private static final long NOW = Instant.parse("2026-10-22T18:15:30Z").toEpochMilli();

    private static final class Fake implements SelfPliAugmenter.Host, SelfPliAugmenter.Clock {
        String remarks = "";
        String managed = "";
        String biometrics = "";
        String physiology = "";
        String lastLog = "";
        int remarkWrites, biometricWrites;
        long now = NOW;
        Runnable scheduled;
        long delay = -1;

        @Override public String userRemarks() { return remarks; }
        @Override public void setUserRemarks(String value) { remarks = value; remarkWrites++; }
        @Override public String managedRemarks() { return managed; }
        @Override public void setManagedRemarks(String line) { managed = line; }
        @Override public void setBiometrics(WatchSelfStatus.Contribution c) {
            biometrics = c.biometricsXml();
            biometricWrites++;
        }
        @Override public void setPhysiology(WatchSelfStatus.Contribution c) {
            physiology = c.physiologyXml();
        }
        @Override public void log(String message) { lastLog = message; }
        @Override public long now() { return now; }
        @Override public void schedule(Runnable action, long delayMs) { scheduled = action; delay = delayMs; }
        @Override public void cancel(Runnable action) { if (scheduled == action) { scheduled = null; delay = -1; } }

        void advance(long ms) {
            now += ms;
            Runnable action = scheduled;
            if (action != null && ms >= delay) {
                scheduled = null;
                action.run();
            }
        }
    }

    private static SelfPliAugmenter start(Fake fake) {
        SelfPliAugmenter augmenter = new SelfPliAugmenter(fake, fake);
        augmenter.start();
        augmenter.bind("wearos:1", null, null);
        return augmenter;
    }

    @Test public void appendsOneManagedLineAfterUserRemarksAndPublishesBiometrics() throws Exception {
        Fake fake = new Fake();
        fake.remarks = "Medic, call 123";
        SelfPliAugmenter augmenter = start(fake);
        assertTrue(augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 2", 72, NOW)));
        assertEquals("Medic, call 123\nMOPP2; HR: 72 bpm @ 18:15:30Z", fake.remarks);
        assertEquals("MOPP2; HR: 72 bpm @ 18:15:30Z", fake.managed);
        assertTrue(fake.biometrics.contains("<uid>WATCH-UID</uid><hr sampleTime='2026-10-22T18:15:30Z'>72</hr>"));
        assertEquals("<physiology><device><model>WEAROS</model><uid>WATCH-UID</uid>"
                + "<hr>72</hr></device></physiology>", fake.physiology);
        assertEquals("Medic, call 123\nMOPP2; HR: 72 bpm @ 18:15:30Z", augmenter.phoneRemarks());
    }

    @Test public void laceUpdatesAndExpiresWithoutRemovingPhoneRemarks() throws Exception {
        Fake fake = new Fake();
        fake.remarks = "phone remarks";
        SelfPliAugmenter augmenter = start(fake);
        assertTrue(augmenter.accept("wearos:1", snapshot("s1", 0, null, null, 0).put("lace", lace())));
        String line = "LACE: L:YELLOW A:GREEN C:RED E:BLACK (WIA U:1 P:0 R:2 KIA:0)";
        assertEquals("phone remarks\n" + line, fake.remarks);
        assertTrue(augmenter.accept("wearos:1", snapshot("s1", 1, "MOPP 1", null, 0)
                .put("lace", lace().put("kia", -1))));
        assertEquals("phone remarks\nMOPP1", fake.remarks);
        assertTrue(fake.lastLog.contains("invalid LACE"));
        assertTrue(augmenter.accept("wearos:1", snapshot("s1", 2, null, null, 0).put("lace", lace())));
        fake.advance(WatchSelfStatus.SNAPSHOT_TTL_MS);
        assertEquals("phone remarks", fake.remarks);
        assertTrue(augmenter.accept("wearos:1", snapshot("s1", 3, null, null, 0).put("lace", lace())));
        augmenter.clear("watch disconnected");
        assertEquals("phone remarks", fake.remarks);
    }

    @Test public void producerEnvelopeUpdatesAndRemovesLaceWithoutChangingPhoneText() throws Exception {
        Fake fake = new Fake();
        fake.remarks = "phone remarks";
        SelfPliAugmenter augmenter = start(fake);
        JSONObject envelope = new JSONObject("{\"vers\":1,\"msgType\":\"self_status\","
                + "\"msgUid\":\"WATCH-UID\",\"src\":\"wearos\",\"payload\":{"
                + "\"version\":1,\"session\":\"s1\",\"seq\":0,\"deviceUid\":\"WATCH-UID\","
                + "\"model\":\"WEAROS\",\"ppe\":null,\"physio\":null,\"lace\":{"
                + "\"liquid\":\"YELLOW\",\"ammo\":\"GREEN\",\"casualty\":\"RED\","
                + "\"equipment\":\"BLACK\",\"urgentWia\":1,\"priorityWia\":0,"
                + "\"routineWia\":2,\"kia\":0,\"savedAt\":\"2020-01-01T00:00:00Z\","
                + "\"liquidNeeds\":\"  water; ice  \",\"ammoDetails\":\"\","
                + "\"equipmentNotes\":\"   \"}}}");
        JSONObject payload = envelope.getJSONObject("payload");
        assertTrue(augmenter.accept("wearos:1", payload));
        assertEquals("phone remarks\nLACE: L:YELLOW A:GREEN C:RED E:BLACK"
                + " (WIA U:1 P:0 R:2 KIA:0) - Liquid: water; ice", fake.remarks);
        payload.put("seq", 1).put("lace", JSONObject.NULL);
        assertTrue(augmenter.accept("wearos:1", payload));
        assertEquals("phone remarks", fake.remarks);
    }

    @Test public void repeatedSnapshotsAreIdempotentAndUpdatesReplaceTheLine() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = start(fake);
        augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 2", null, 0));
        augmenter.accept("wearos:1", snapshot("s1", 1, "MOPP 2", null, 0));
        augmenter.accept("wearos:1", snapshot("s1", 2, "MOPP 2", null, 0));
        assertEquals("MOPP2", fake.remarks);
        assertEquals(1, fake.remarkWrites);
        augmenter.accept("wearos:1", snapshot("s1", 3, "MOPP 4", null, 0));
        assertEquals("MOPP4", fake.remarks);
    }

    @Test public void pairedWatchUidFollowsAuthorizedSnapshotsAndClearsOnDisconnect() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = start(fake);
        java.util.List<String> paired = new java.util.ArrayList<>();
        augmenter.setPairedWatchListener(paired::add);
        assertTrue(augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 2", null, 0)));
        augmenter.bind("wearos:2", null, null);
        assertTrue(augmenter.accept("wearos:2", snapshot("s2", 0, "MOPP 1", null, 0)));
        augmenter.clear("watch disconnected");
        assertEquals(java.util.Arrays.asList(null, "WATCH-UID", null, "WATCH-UID", null), paired);
    }

    @Test public void disconnectRemovesOnlyWatchContributions() throws Exception {
        Fake fake = new Fake();
        fake.remarks = "line one\nline two";
        SelfPliAugmenter augmenter = start(fake);
        augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 1", 65, NOW));
        augmenter.clear("watch disconnected");
        assertEquals("line one\nline two", fake.remarks);
        assertEquals("", fake.managed);
        assertEquals("", fake.biometrics);
        assertEquals("", fake.physiology);
        assertNull(fake.scheduled);
    }

    @Test public void physioExpiresOnScheduleWhilePpeRemainsThenSnapshotTtlClearsAll() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = start(fake);
        augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 0", 90, NOW));
        assertEquals(WatchSelfStatus.PHYSIO_MAX_AGE_MS, fake.delay);
        fake.advance(WatchSelfStatus.PHYSIO_MAX_AGE_MS);
        assertEquals("MOPP0", fake.remarks);
        assertEquals("", fake.biometrics);
        assertEquals("", fake.physiology);
        fake.advance(WatchSelfStatus.SNAPSHOT_TTL_MS - WatchSelfStatus.PHYSIO_MAX_AGE_MS);
        assertEquals("", fake.remarks);
        assertNull(fake.scheduled);
    }

    @Test public void physiologyStopsOnNotWornSnapshotAndStaleKeepalive() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = start(fake);
        augmenter.accept("wearos:1", snapshot("s1", 0, null, 72, NOW + 30_000));
        assertFalse(fake.physiology.isEmpty());
        fake.advance(WatchSelfStatus.PHYSIO_MAX_AGE_MS);
        assertEquals("stale snapshot is withheld even when sample is still fresh", "", fake.physiology);
        assertFalse(fake.biometrics.isEmpty());
        augmenter.accept("wearos:1", snapshot("s1", 1, null, 80, fake.now));
        assertFalse(fake.physiology.isEmpty());
        augmenter.accept("wearos:1", snapshot("s1", 2, null, null, 0));
        assertEquals("", fake.physiology);
    }

    @Test public void physiologyDoesNotReplaceAnyOtherProvider() {
        java.util.Map<String, String> details = new java.util.HashMap<>();
        String own = new String("physiology");
        details.put("physiology", own);
        assertTrue(SelfPliAugmenter.physiologyKeyAvailable(details, own, value -> value));
        details.put("other-provider", "physiology");
        assertFalse(SelfPliAugmenter.physiologyKeyAvailable(details, own, value -> value));
        details.remove("other-provider");
        details.put("physiology", "other");
        assertFalse(SelfPliAugmenter.physiologyKeyAvailable(details, own, value -> value));
    }

    @Test public void userEditedManagedLineIsNeverStripped() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = start(fake);
        augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 3", null, 0));
        fake.remarks = "MOPP3 (checked by medic)";
        augmenter.clear("watch disconnected");
        assertEquals("MOPP3 (checked by medic)", fake.remarks);
        assertEquals("", fake.managed);
    }

    @Test public void startupRemovesLineLeftByPreviousProcessButKeepsUserText() {
        Fake fake = new Fake();
        fake.remarks = "keep me\nMOPP2";
        fake.managed = "MOPP2";
        start(fake);
        assertEquals("keep me", fake.remarks);
        assertEquals("", fake.managed);

        Fake untouched = new Fake();
        untouched.remarks = "MOPP2";
        start(untouched);
        assertEquals("unmanaged text is never stripped", "MOPP2", untouched.remarks);
        assertEquals(0, untouched.remarkWrites);
    }

    @Test public void rejectedOrStaleOrderSnapshotsChangeNothing() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = start(fake);
        augmenter.accept("wearos:1", snapshot("s1", 3, "MOPP 2", null, 0));
        assertFalse(augmenter.accept("wearos:1", snapshot("s1", 2, "MOPP 0", null, 0)));
        assertFalse(augmenter.accept("wearos:1", snapshot("s1", 4, "MOPP 9", null, 0)));
        assertFalse(augmenter.accept("wearos:1", null));
        assertEquals("MOPP2", fake.remarks);
    }

    @Test public void unboundOrOldLinkSnapshotsAreRejectedAfterReconnect() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = new SelfPliAugmenter(fake, fake);
        augmenter.start();
        assertFalse("nothing is accepted before a link is authorized",
                augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 2", null, 0)));
        augmenter.bind("wearos:1", null, null);
        assertTrue(augmenter.accept("wearos:1", snapshot("s1", 0, "MOPP 2", null, 0)));
        augmenter.clear("watch disconnected");
        augmenter.bind("wearos:2", null, null);
        assertTrue(augmenter.accept("wearos:2", snapshot("s2", 0, "MOPP 4", null, 0)));
        assertFalse("delayed old-generation snapshot",
                augmenter.accept("wearos:1", snapshot("s1", 99, "MOPP 1", null, 0)));
        assertFalse("old session replayed on the current generation",
                augmenter.accept("wearos:2", snapshot("s1", 100, "MOPP 1", null, 0)));
        assertEquals("MOPP4", fake.remarks);
    }

    @Test public void garminBindingRequiresHelloSessionAndWatchUid() throws Exception {
        Fake fake = new Fake();
        SelfPliAugmenter augmenter = new SelfPliAugmenter(fake, fake);
        augmenter.start();
        augmenter.bind("garmin:r2", "r2", "WATCH-UID");
        assertFalse(augmenter.accept("garmin:r2", snapshot("r1", 0, "MOPP 1", null, 0)));
        assertFalse(augmenter.accept("garmin:r2",
                snapshot("r2", 0, "MOPP 1", null, 0).put("deviceUid", "OTHER")));
        assertTrue(augmenter.accept("garmin:r2", snapshot("r2", 0, "MOPP 1", null, 0)));
        assertEquals("MOPP1", fake.remarks);
        augmenter.bind("garmin:r3", "r3", "WATCH-UID");
        assertEquals("rebinding to a new session removes the old contribution", "", fake.remarks);
        augmenter.bind("garmin:r3", "r3", "WATCH-UID");
        assertTrue(augmenter.accept("garmin:r3", snapshot("r3", 0, "MOPP 3", null, 0)));
        augmenter.bind("garmin:r3", "r3", "WATCH-UID");
        assertEquals("a repeated hello keeps the current contribution", "MOPP3", fake.remarks);
    }

    @Test public void remarksHelperHandlesEmptyAndUnmanagedText() {        assertEquals("", SelfStatusRemarks.apply(null, null, ""));
        assertEquals("MOPP0", SelfStatusRemarks.apply("", "", "MOPP0"));
        assertEquals("a\nMOPP0", SelfStatusRemarks.apply("a\nMOPP1", "MOPP1", "MOPP0"));
        assertEquals("a", SelfStatusRemarks.strip("a\nMOPP1", "MOPP1"));
        assertEquals("a MOPP1", SelfStatusRemarks.strip("a MOPP1", "MOPP1"));
    }
}
