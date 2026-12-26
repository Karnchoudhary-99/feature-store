package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Data mutations in the audit log — and the privacy rule: no event
 * ever carries an entity id or an ingested value.
 */
class AuditDataTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef(
                "txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
    }

    private AuditEvent lastEvent() {
        List<AuditEvent> log = store.auditLog();
        return log.get(log.size() - 1);
    }

    @Test
    void aSingleIngestRecordsFeatureAndEventTimeOnly() {
        store.ingest("user-42", "plan", "pro", T0);
        AuditEvent event = lastEvent();
        assertEquals(AuditAction.VALUE_INGESTED, event.action());
        assertEquals("plan", event.subject());
        assertEquals("event_time=" + T0, event.detail());
        assertFalse(event.summary().contains("user-42"));
        assertFalse(event.summary().contains("pro"));
    }

    @Test
    void aRefusedIngestRecordsNothing() {
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("user-42", "nope", 1, T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("user-42", "txn_count_7d", "many", T0));
        assertEquals(2, store.auditLog().size());
    }

    @Test
    void aBatchIsOneSummaryEventNotOnePerRow() {
        BatchIngestResult result = store.ingestCsv("""
                entity_id,feature,value,event_time
                user-42,plan,pro,2026-12-01T00:00:00Z
                user-43,plan,free,2026-12-01T00:00:00Z
                user-44,nope,1,2026-12-01T00:00:00Z
                """);
        assertEquals(2, result.ingested());
        assertEquals(3, store.auditLog().size(), "2 registrations + 1 batch summary");
        AuditEvent event = lastEvent();
        assertEquals(AuditAction.BATCH_INGESTED, event.action());
        assertNull(event.subject());
        assertEquals("format=csv total_rows=3 ingested=2 rejected=1", event.detail());
    }

    @Test
    void aJsonlBatchSummarisesTheSameWay() {
        store.ingestJsonl(
                "{\"entity_id\":\"user-42\",\"feature\":\"plan\",\"value\":\"pro\","
                        + "\"event_time\":\"2026-12-01T00:00:00Z\"}\n");
        assertEquals("format=jsonl total_rows=1 ingested=1 rejected=0",
                lastEvent().detail());
    }

    @Test
    void aBatchThatNeverStartsRecordsNothing() {
        assertThrows(IllegalArgumentException.class,
                () -> store.ingestCsv("wrong,header\nuser-42,plan\n"));
        assertEquals(2, store.auditLog().size());
        // And row auditing is back on afterwards.
        store.ingest("user-42", "plan", "pro", T0);
        assertEquals(AuditAction.VALUE_INGESTED, lastEvent().action());
    }

    @Test
    void erasureProvesItselfWithoutNamingTheEntity() {
        store.ingest("user-42", "plan", "pro", T0);
        store.ingest("user-42", "txn_count_7d", 12, T0);
        store.eraseEntity("user-42");
        AuditEvent event = lastEvent();
        assertEquals(AuditAction.ENTITY_ERASED, event.action());
        assertNull(event.subject());
        assertEquals("existed=true values_removed=2 "
                + "features_affected=txn_count_7d,plan", event.detail());
        for (AuditEvent each : store.auditLog()) {
            assertFalse(each.summary().contains("user-42"),
                    "no event may remember the erased entity: " + each.summary());
        }
    }

    @Test
    void aRetriedErasureIsRecordedAsFindingNothing() {
        store.eraseEntity("ghost");
        AuditEvent event = lastEvent();
        assertEquals(AuditAction.ENTITY_ERASED, event.action());
        assertTrue(event.detail().startsWith("existed=false values_removed=0"));
    }

    @Test
    void perFeatureErasureNamesTheFeatureNotTheEntity() {
        store.ingest("user-42", "plan", "pro", T0);
        store.eraseEntityFeature("user-42", "plan");
        AuditEvent event = lastEvent();
        assertEquals(AuditAction.ENTITY_FEATURE_ERASED, event.action());
        assertEquals("plan", event.subject());
        assertEquals("existed=true values_removed=1", event.detail());
        store.eraseEntityFeature("user-42", "plan");
        assertEquals("existed=false values_removed=0", lastEvent().detail());
    }

    @Test
    void compactionRecordsCutoffAndCounts() {
        store.ingest("user-42", "plan", "free", T0);
        store.ingest("user-42", "plan", "pro", T0.plus(Duration.ofDays(10)));
        store.ingest("user-42", "plan", "team", T0.plus(Duration.ofDays(20)));
        Instant cutoff = T0.plus(Duration.ofDays(15));
        store.compact(cutoff);
        AuditEvent event = lastEvent();
        assertEquals(AuditAction.HISTORY_COMPACTED, event.action());
        assertNull(event.subject(), "whole-store compaction names no single feature");
        assertTrue(event.detail().contains("cutoff=" + cutoff));
        assertTrue(event.detail().contains("values_removed=1"));
        assertTrue(event.detail().contains("anchors_kept=1"));
    }

    @Test
    void perFeatureCompactionNamesTheFeature() {
        store.compact("plan", T0);
        assertEquals("plan", lastEvent().subject());
        assertTrue(lastEvent().detail().contains("values_removed=0"),
                "an idempotent no-op compaction is still an operation performed");
    }

    @Test
    void sequencesStayGaplessAcrossEveryKindOfMutation() {
        store.ingest("user-42", "plan", "pro", T0);
        store.registerView(new FeatureView("churn", 1, List.of("plan")));
        store.ingestCsv("entity_id,feature,value,event_time\n"
                + "user-43,plan,free,2026-12-01T00:00:00Z\n");
        store.eraseEntity("user-43");
        store.compact(T0);
        List<AuditEvent> log = store.auditLog();
        for (int i = 0; i < log.size(); i++) {
            assertEquals(i + 1, log.get(i).sequence());
        }
    }
}
