package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The audit log survives a snapshot verbatim — replay writes no
 * fresh events, sequences continue, and pre-audit snapshots load.
 */
class AuditSnapshotTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore busyStore() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "txn_count_7d")));
        store.ingest("user-42", "plan", "pro", T0);
        store.eraseEntity("ghost");
        return store;
    }

    @Test
    void theLogRoundTripsVerbatim() {
        FeatureStore store = busyStore();
        String snapshot = StoreSnapshot.capture(store);
        assertTrue(snapshot.contains("\"kind\":\"audit\""));
        assertTrue(snapshot.contains("\"audit\":5"));
        FeatureStore restored = StoreSnapshot.restore(snapshot);
        assertEquals(store.auditLog(), restored.auditLog());
        assertEquals(snapshot, StoreSnapshot.capture(restored),
                "capture is byte-identical after a restore");
    }

    @Test
    void sequencesContinueAfterRestoreInsteadOfRestarting() {
        FeatureStore restored = StoreSnapshot.restore(StoreSnapshot.capture(busyStore()));
        assertEquals(5, restored.lastAuditSequence());
        restored.ingest("user-43", "plan", "free", T0);
        AuditEvent next = restored.auditLog().get(5);
        assertEquals(6, next.sequence());
        assertEquals(AuditAction.VALUE_INGESTED, next.action());
    }

    @Test
    void replayWritesNoFreshEvents() {
        // 2 features + 1 view + 1 value would be 4 events if replay
        // recorded; the restored log is the original 5, not 9.
        FeatureStore restored = StoreSnapshot.restore(StoreSnapshot.capture(busyStore()));
        assertEquals(5, restored.auditLog().size());
    }

    @Test
    void aPreAuditSnapshotLoadsWithAnEmptyLog() {
        String old = """
                {"kind":"header","format":"feature-store-snapshot","version":1}
                {"kind":"feature","name":"plan","type":"CATEGORICAL","default":"free","ttl":null}
                {"kind":"value","entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-01T00:00:00Z"}
                {"kind":"end","features":1,"derived":0,"views":0,"values":1,"entities":1}
                """;
        FeatureStore restored = StoreSnapshot.restore(old);
        assertEquals(List.of(), restored.auditLog());
        restored.ingest("user-42", "plan", "team", T0);
        assertEquals(1, restored.lastAuditSequence(),
                "history before the snapshot is unknown, so numbering starts here");
    }

    @Test
    void anEmptyStoreSnapshotHasNoAuditLines() {
        String snapshot = StoreSnapshot.capture(new FeatureStore());
        assertFalse(snapshot.contains("audit"));
        assertEquals(List.of(), StoreSnapshot.restore(snapshot).auditLog());
    }

    @Test
    void aSubjectlessEventRoundTripsAsNull() {
        FeatureStore restored = StoreSnapshot.restore(StoreSnapshot.capture(busyStore()));
        AuditEvent erasure = restored.auditLog(AuditAction.ENTITY_ERASED).get(0);
        assertEquals(null, erasure.subject());
    }

    @Test
    void aClosingCountThatDisagreesIsRefused() {
        String snapshot = StoreSnapshot.capture(busyStore())
                .replace("\"audit\":5", "\"audit\":4");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(e.getMessage().contains("closing audit count 4"));
    }

    @Test
    void auditLinesWithoutAClosingCountAreRefused() {
        String snapshot = StoreSnapshot.capture(busyStore())
                .replace(",\"audit\":5", "");
        assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
    }

    @Test
    void aGapInTheSequenceIsRefused() {
        String snapshot = StoreSnapshot.capture(busyStore())
                .replace("\"sequence\":3", "\"sequence\":30");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(e.getMessage().contains("gapless"));
    }

    @Test
    void anUnknownActionIsRefusedWithItsLine() {
        String snapshot = StoreSnapshot.capture(busyStore())
                .replace("VIEW_PUBLISHED", "VIEW_DELETED");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(e.getMessage().contains("unknown audit action 'VIEW_DELETED'"));
        assertTrue(e.getMessage().contains("snapshot line"));
    }

    @Test
    void anAuditLineBeforeTheDefinitionsIsOutOfOrder() {
        String snapshot = """
                {"kind":"header","format":"feature-store-snapshot","version":1}
                {"kind":"audit","sequence":1,"action":"FEATURE_REGISTERED","subject":"plan","detail":"type=X"}
                {"kind":"feature","name":"plan","type":"CATEGORICAL","default":"free","ttl":null}
                {"kind":"end","features":1,"derived":0,"views":0,"values":0,"entities":0,"audit":1}
                """;
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(e.getMessage().contains("out of order"));
    }
}
