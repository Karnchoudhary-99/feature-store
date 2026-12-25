package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Deprecation stops new data, not old reads: ingestion (single and
 * batch, per row) is refused with the reason and replacement,
 * while serving and training over the existing history keep
 * working for consumers pinned to the feature.
 */
class DeprecationIngestTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DEC20 = Instant.parse("2026-12-20T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef(
                "txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(30)));
        store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.ingest("user-42", "txn_count_7d", 7, DEC1);
        store.deprecate("txn_count_7d", "superseded by the 28-day window",
                "txn_count_28d", DEC20);
    }

    @Test
    void singleIngestIsRefusedAndRecordsNothing() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.ingest("user-42", "txn_count_7d", 9, DEC20));
        assertTrue(e.getMessage().contains("is deprecated"));
        assertTrue(e.getMessage().contains("use 'txn_count_28d' instead"));
        // The refused write did not land; the old value still serves.
        assertEquals(7.0, store.latest("user-42", "txn_count_7d").orElseThrow().value());
    }

    @Test
    void batchIngestReportsDeprecatedRowsPerLine() {
        BatchIngestResult result = store.ingestCsv("""
                entity_id,feature,value,event_time
                user-42,plan,pro,2026-12-20T00:00:00Z
                user-42,txn_count_7d,9,2026-12-20T00:00:00Z
                """);
        assertEquals(1, result.ingested());
        assertEquals(1, result.errors().size());
        assertEquals(3, result.errors().get(0).line());
        assertTrue(result.errors().get(0).message().contains("is deprecated"));
        assertEquals("pro", store.latest("user-42", "plan").orElseThrow().value());
    }

    @Test
    void servingAndTrainingOverHistoryStillWork() {
        assertEquals(7.0, store.online("user-42", "txn_count_7d", DEC20)
                .orElseThrow().value());
        FeatureVector vector = store.vector("user-42", List.of("txn_count_7d"), DEC20);
        assertEquals(7.0, vector.values().get("txn_count_7d"));
        assertTrue(vector.defaulted().isEmpty());
        TrainingSet set = store.trainingSet(
                List.of("txn_count_7d"),
                List.of(new LabelledExample("user-42", DEC20, true)));
        assertEquals(7.0, set.rows().get(0).features().values().get("txn_count_7d"));
    }

    @Test
    void reactivationAllowsIngestionAgain() {
        store.reactivate("txn_count_7d");
        store.ingest("user-42", "txn_count_7d", 9, DEC20);
        assertEquals(9.0, store.latest("user-42", "txn_count_7d").orElseThrow().value());
    }

    @Test
    void otherFeaturesIngestNormally() {
        store.ingest("user-42", "txn_count_28d", 21, DEC20);
        assertEquals(21.0, store.latest("user-42", "txn_count_28d").orElseThrow().value());
    }
}
