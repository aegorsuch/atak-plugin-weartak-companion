package com.weartak.atak.weartak_companion.plugin;

import org.junit.Test;
import static org.junit.Assert.*;

public class GatewayPointLedgerTest {
    @Test public void onlyOwnerCanDeleteAnUnchangedPointAtCurrentOrNewerTime() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        String revision = ledger.begin("point", "watch-a", 100);
        ledger.imported("point", revision, "original");
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> ledger.delete("point", "watch-b", 200, "original", "delete"));
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> ledger.delete("unknown", "watch-a", 200, null, "delete"));
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> ledger.delete("point", "watch-a", 99, "original", "delete"));
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> ledger.delete("point", "watch-a", 200, "edited", "delete"));
        assertTrue(ledger.delete("point", "watch-a", 100, "original", "delete"));
        assertEquals("delete", ledger.deletion("point"));
    }

    @Test public void tombstonesSurviveRestartAndBlockEveryQueuedOrReplayedPointRevision() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        String revision = ledger.begin("point", "watch", 100);
        ledger.imported("point", revision, "original");
        ledger.delete("point", "watch", 200, "original", "delete-xml");
        GatewayPointLedger restored = new GatewayPointLedger(ledger.save());
        assertNull(restored.begin("point", "watch", 99));
        assertNull(restored.begin("point", "watch", 300));
        assertTrue(restored.deleted("point"));
        assertEquals("delete-xml", restored.deletions().get("point"));
        assertFalse(restored.delete("point", "watch", 200, null, "repeat"));
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> restored.delete("point", "watch", 200, "foreign-copy", "repeat"));
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> restored.delete("point", "other", 300, null, "repeat"));
    }

    @Test public void newerImportsFenceLateCallbacksAndStaleDeletionsAcrossReconnect() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        String old = ledger.begin("point", "watch", 100);
        String current = ledger.begin("point", "watch", 200);
        assertFalse(ledger.imported("point", old, "old"));
        assertTrue(ledger.imported("point", current, "current"));
        GatewayPointLedger restored = new GatewayPointLedger(ledger.save());
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> restored.delete("point", "watch", 150, "current", "delete"));
        assertTrue(restored.delete("point", "watch", 200, "current", "delete"));
    }

    @Test public void externalImportsInvalidateDeletionUntilANewOwnedRevisionArrives() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        String revision = ledger.begin("point", "watch", 100);
        ledger.imported("point", revision, "original");
        ledger.invalidate("point");
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> ledger.delete("point", "watch", 200, "original", "delete"));
        String updated = ledger.begin("point", "watch", 300);
        ledger.imported("point", updated, "updated");
        assertTrue(ledger.delete("point", "watch", 400, "updated", "delete"));
    }

    @Test public void exactNetworkEchoDoesNotInvalidateOwnedPointButChangedRevisionDoes() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        String revision = ledger.begin("point", "watch", 100);
        ledger.imported("point", revision, "content-and-source-time");
        ledger.observe("point", "content-and-source-time");
        assertTrue(ledger.delete("point", "watch", 200, "content-and-source-time", "delete"));
        String another = ledger.begin("another", "watch", 100);
        ledger.imported("another", another, "original-time");
        ledger.observe("another", "newer-time");
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> ledger.delete("another", "watch", 200, "newer-time", "delete"));
    }

    @Test public void deletionRequiresConfirmedAsyncImportAndCannotBeUndoneByLateCallbacks() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        String revision = ledger.begin("point", "watch", 100);
        assertThrows(GatewayPointLedger.RejectedDeletion.class,
                () -> ledger.delete("point", "watch", 200, null, "delete"));
        ledger.imported("point", revision, "original");
        ledger.delete("point", "watch", 200, null, "delete");
        assertTrue(ledger.matchesRevision("point", revision));
        assertFalse(ledger.imported("point", revision, "late"));
        assertNull(ledger.begin("point", "watch", 100));
    }

    @Test public void ownershipAndCorruptPersistenceFailClosed() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        ledger.begin("point", "watch-a", 100);
        assertThrows(IllegalArgumentException.class, () -> ledger.begin("point", "watch-b", 200));
        assertThrows(IllegalArgumentException.class, () -> new GatewayPointLedger(
                "{\"point\":{\"owner\":\"watch\",\"time\":0,\"revision\":\"r\"}}"));
        assertThrows(IllegalArgumentException.class, () -> new GatewayPointLedger("not-json"));
    }

    @Test public void fullLedgerRejectsNewPointsInsteadOfEvictingDeletionProtection() {
        GatewayPointLedger ledger = new GatewayPointLedger("{}");
        String revision = ledger.begin("deleted", "watch", 100);
        ledger.imported("deleted", revision, "original");
        ledger.delete("deleted", "watch", 200, null, "delete");
        for (int i = 1; i < 2048; i++) ledger.begin("point-" + i, "watch", 100);
        assertThrows(IllegalStateException.class, () -> ledger.begin("overflow", "watch", 300));
        assertTrue(new GatewayPointLedger(ledger.save()).deleted("deleted"));
    }
}
