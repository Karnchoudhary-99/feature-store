package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConstraintIngestTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("score", FeatureType.NUMERIC, 0,
                ValueConstraints.range(0.0, 1.0)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free",
                ValueConstraints.allowed("free", "pro", "team")));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                ValueConstraints.atLeast(0)));
        return store;
    }

    @Test
    void inDomainValuesIngestAndServe() {
        FeatureStore store = store();
        store.ingest("user-1", "score", 1.0, T0);
        store.ingest("user-1", "plan", "pro", T0);
        FeatureVector vector = store.vector("user-1", List.of("score", "plan"), T0);
        assertEquals(1.0, vector.values().get("score"));
        assertEquals("pro", vector.values().get("plan"));
        assertTrue(vector.defaulted().isEmpty());
    }

    @Test
    void outOfDomainValueIsRejectedAndNothingIsRecorded() {
        FeatureStore store = store();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.ingest("user-1", "score", 1.5, T0));
        assertTrue(e.getMessage().contains("above the declared maximum"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("user-1", "plan", "enterprise", T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("user-1", "txn_count_7d", -3, T0));
        // Rejected writes leave no trace: the entity is still unknown
        // and serving defaults visibly.
        assertTrue(store.entityIds().isEmpty());
        FeatureVector vector = store.vector("user-1", List.of("score", "plan"), T0);
        assertEquals(java.util.Set.of("score", "plan"), vector.defaulted());
    }

    @Test
    void rejectedOverwriteKeepsThePreviousValue() {
        FeatureStore store = store();
        store.ingest("user-1", "score", 0.4, T0);
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("user-1", "score", 9.9, T0));
        assertEquals(0.4, store.vector("user-1", List.of("score"), T0).values().get("score"));
    }

    @Test
    void csvBatchReportsOutOfDomainRowsAndLandsGoodOnes() {
        FeatureStore store = store();
        BatchIngestResult result = store.ingestCsv("""
                entity_id,feature,value,event_time
                user-1,score,0.5,2026-12-01T00:00:00Z
                user-2,score,7.5,2026-12-01T00:00:00Z
                user-3,plan,enterprise,2026-12-01T00:00:00Z
                user-4,plan,team,2026-12-01T00:00:00Z
                """);
        assertEquals(4, result.totalRows());
        assertEquals(2, result.ingested());
        assertEquals(2, result.errors().size());
        assertEquals(3, result.errors().get(0).line());
        assertTrue(result.errors().get(0).message().contains("declared maximum"),
                result.errors().get(0).message());
        assertEquals(4, result.errors().get(1).line());
        assertTrue(result.errors().get(1).message().contains("declared values"),
                result.errors().get(1).message());
        assertEquals("team",
                store.vector("user-4", List.of("plan"), T0).values().get("plan"));
    }

    @Test
    void jsonlBatchReportsOutOfDomainRows() {
        FeatureStore store = store();
        BatchIngestResult result = store.ingestJsonl("""
                {"entity_id":"user-1","feature":"txn_count_7d","value":-1,"event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-1","feature":"txn_count_7d","value":12,"event_time":"2026-12-01T00:00:00Z"}
                """);
        assertEquals(1, result.ingested());
        assertEquals(1, result.errors().size());
        assertTrue(result.errors().get(0).message().contains("declared minimum"),
                result.errors().get(0).message());
        assertEquals(12.0, store.vector("user-1", List.of("txn_count_7d"), T0)
                .values().get("txn_count_7d"));
    }
}
