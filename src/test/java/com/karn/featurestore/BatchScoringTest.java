package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BatchScoringTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant AT = T0.plus(Duration.ofDays(3));

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef(
                "txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerView(new FeatureView(
                "churn", 1, List.of("txn_count_7d", "plan"), "first cut"));
        store.ingest("u1", "txn_count_7d", 5, T0);
        store.ingest("u1", "plan", "pro", T0);
        store.ingest("u2", "plan", "team", T0);
        // u3 is unknown to the store entirely.
    }

    @Test
    void rowsComeBackInSuppliedOrderWithCoverageSummary() {
        BatchScoreResult result = store.batchScore(
                List.of("u2", "u1", "u3"), "churn", 1, AT);
        assertEquals("churn@v1", result.viewId());
        assertEquals(AT, result.at());
        assertEquals(List.of("txn_count_7d", "plan"), result.featureNames());
        assertEquals(List.of("u2", "u1", "u3"),
                result.rows().stream().map(BatchScoreRow::entityId).toList());
        assertEquals(1, result.fullyObservedRows());
        assertEquals(1.0 / 3.0, result.fullyObservedRate(), 1e-9);
        assertEquals(Map.of("txn_count_7d", 2, "plan", 1),
                result.defaultedCounts());
        assertTrue(result.rows().get(1).fullyObserved());
        assertFalse(result.rows().get(0).fullyObserved());
        assertTrue(result.summary().contains("1/3 fully observed"));
    }

    @Test
    void batchRowMatchesSingleServingExactly() {
        BatchScoreResult result = store.batchScore(
                List.of("u1", "u2"), List.of("plan", "txn_count_7d"), AT);
        assertEquals("", result.viewId());
        for (BatchScoreRow row : result.rows()) {
            FeatureVector served = store.vector(
                    row.entityId(), List.of("plan", "txn_count_7d"), AT);
            assertEquals(served.values(), row.features().values());
            assertEquals(served.defaulted(), row.features().defaulted());
        }
    }

    @Test
    void staleAtTheScoringInstantDefaultsVisibly() {
        // Ten days on, u1's txn_count_7d is past its 7-day TTL while
        // plan (no TTL) still serves.
        BatchScoreResult result = store.batchScore(
                List.of("u1"), "churn", 1, T0.plus(Duration.ofDays(10)));
        BatchScoreRow row = result.rows().get(0);
        assertEquals(0.0, row.features().get("txn_count_7d"));
        assertTrue(row.features().wasDefaulted("txn_count_7d"));
        assertEquals("pro", row.features().get("plan"));
        assertEquals(0, result.fullyObservedRows());
    }

    @Test
    void futureValuesAreInvisibleAtTheScoringInstant() {
        store.ingest("u2", "txn_count_7d", 9, AT.plus(Duration.ofDays(1)));
        BatchScoreResult result = store.batchScore(
                List.of("u2"), "churn", 1, AT);
        assertTrue(result.rows().get(0).features()
                .wasDefaulted("txn_count_7d"));
    }

    @Test
    void wholeBatchIsValidatedBeforeAnyRowIsScored() {
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of(), "churn", 1, AT));
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of("u1", " "), "churn", 1, AT));
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of("u1", "u1"), "churn", 1, AT));
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of("u1"), List.of(), AT));
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of("u1"),
                        List.of("plan", "plan"), AT));
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of("u1"), List.of("nope"), AT));
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of("u1"), "churn", 99, AT));
        assertThrows(IllegalArgumentException.class, () ->
                store.batchScore(List.of("u1"), "nope", 1, AT));
    }

    @Test
    void resultRecordRefusesMismatchedRows() {
        FeatureVector wrong = store.vector("u1", List.of("plan"), AT);
        assertThrows(IllegalArgumentException.class, () ->
                new BatchScoreResult("", AT, List.of("txn_count_7d"),
                        List.of(new BatchScoreRow("u1", wrong))));
        assertThrows(IllegalArgumentException.class, () ->
                new BatchScoreResult("", AT, List.of("plan"), List.of()));
    }
}
