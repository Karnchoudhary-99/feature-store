package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Derived entries diff through their inputs: the kind follows the
 * inherited status, so an input ageing out defaults the derived
 * entry in the diff exactly as it does in serving.
 */
class DerivedDiffTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 50)));
    }

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    @Test
    void derivedValueChangeCarriesDelta() {
        store.ingest("u1", "txn_count_7d", 10, day(0));
        store.ingest("u1", "spend_7d", 100, day(0));
        store.ingest("u1", "spend_7d", 250, day(3));
        VectorDiff diff = store.diff("u1",
                List.of("avg_txn_value", "is_high_value"), day(1), day(4));
        FeatureChange avg = diff.change("avg_txn_value").orElseThrow();
        assertTrue(avg.derived());
        assertEquals(ChangeKind.VALUE_CHANGED, avg.kind());
        assertEquals(10.0, avg.beforeValue());
        assertEquals(25.0, avg.afterValue());
        assertEquals(15.0, avg.numericDelta());
        // Newest input event at each end.
        assertEquals(day(0), avg.beforeEventTime());
        assertEquals(day(3), avg.afterEventTime());
        FeatureChange high = diff.change("is_high_value").orElseThrow();
        assertEquals(ChangeKind.UNCHANGED, high.kind());
        assertEquals(false, high.afterValue());
    }

    @Test
    void inputAgeingOutDefaultsDerivedAndChain() {
        store.ingest("u1", "txn_count_7d", 2, day(0));
        store.ingest("u1", "spend_7d", 200, day(0));
        VectorDiff diff = store.diff("u1",
                List.of("avg_txn_value", "is_high_value"), day(1), day(20));
        FeatureChange avg = diff.change("avg_txn_value").orElseThrow();
        assertEquals(ChangeKind.BECAME_DEFAULTED, avg.kind());
        assertEquals(100.0, avg.beforeValue());
        assertEquals(0.0, avg.afterValue());
        assertEquals(ExplanationStatus.STALE, avg.afterStatus());
        assertNull(avg.afterEventTime());
        assertNull(avg.numericDelta());
        FeatureChange high = diff.change("is_high_value").orElseThrow();
        assertEquals(ChangeKind.BECAME_DEFAULTED, high.kind());
        assertEquals(true, high.beforeValue());
        assertEquals(false, high.afterValue());
        assertTrue(diff.anyBecameDefaulted());
        assertEquals(List.of("avg_txn_value", "is_high_value"),
                diff.namesOfKind(ChangeKind.BECAME_DEFAULTED));
    }

    @Test
    void missingInputThenObserved() {
        store.ingest("u1", "spend_7d", 90, day(0));
        store.ingest("u1", "txn_count_7d", 3, day(2));
        VectorDiff diff = store.diff("u1", List.of("avg_txn_value"),
                day(1), day(3));
        FeatureChange avg = diff.changes().get(0);
        assertEquals(ChangeKind.BECAME_OBSERVED, avg.kind());
        assertEquals(ExplanationStatus.MISSING, avg.beforeStatus());
        assertEquals(30.0, avg.afterValue());
    }

    @Test
    void unavailableTransformationDiffsAsDefaulted() {
        // Ratio over a zero count: inputs fresh, transformation
        // refuses — unavailable, and the diff names it as the
        // reason the entry stopped being data.
        store.ingest("u1", "txn_count_7d", 10, day(0));
        store.ingest("u1", "spend_7d", 100, day(0));
        store.ingest("u1", "txn_count_7d", 0, day(2));
        VectorDiff diff = store.diff("u1", List.of("avg_txn_value"),
                day(1), day(3));
        FeatureChange avg = diff.changes().get(0);
        assertEquals(ChangeKind.BECAME_DEFAULTED, avg.kind());
        assertEquals(ExplanationStatus.UNAVAILABLE, avg.afterStatus());
        assertEquals(0.0, avg.afterValue());
    }

    @Test
    void deprecatedDerivedStillDiffsAndIsFlagged() {
        store.ingest("u1", "txn_count_7d", 10, day(0));
        store.ingest("u1", "spend_7d", 100, day(0));
        store.deprecate("avg_txn_value", "superseded", null, day(1));
        VectorDiff diff = store.diff("u1", List.of("avg_txn_value"),
                day(1), day(20));
        FeatureChange avg = diff.changes().get(0);
        assertTrue(avg.deprecated());
        assertEquals(ChangeKind.BECAME_DEFAULTED, avg.kind());
        assertFalse(diff.unchanged());
    }
}
