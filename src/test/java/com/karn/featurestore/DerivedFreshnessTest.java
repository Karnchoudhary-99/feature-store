package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DerivedFreshnessTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 50)));
    }

    private void ingestPair(String entity, Instant when) {
        store.ingest(entity, "spend_7d", 120, when);
        store.ingest(entity, "txn_count_7d", 12, when);
    }

    @Test
    void derivedFreshWhenInputsFreshWithLimitingInputAge() {
        store.ingest("u1", "spend_7d", 120, T0.plus(Duration.ofDays(8)));
        store.ingest("u1", "txn_count_7d", 12, T0.plus(Duration.ofDays(5)));
        FeatureFreshness row = store.freshness("avg_txn_value", T0.plus(Duration.ofDays(10)));
        assertTrue(row.derived());
        assertEquals(1, row.fresh());
        // Effective event is the oldest input: the limiting one.
        assertEquals(T0.plus(Duration.ofDays(5)), row.newestEventTime());
        assertEquals(Duration.ofDays(5), row.maxAge());
    }

    @Test
    void derivedStaleWhenAnyInputStale() {
        ingestPair("u1", T0);
        store.ingest("u1", "spend_7d", 200, T0.plus(Duration.ofDays(9)));
        FeatureFreshness row = store.freshness("avg_txn_value", T0.plus(Duration.ofDays(10)));
        assertEquals(1, row.stale(), "txn_count_7d aged out even though spend is fresh");
        assertEquals(List.of("u1"), row.staleEntityIds());
        // Chained derived inherits the same verdict.
        assertEquals(1, store.freshness("is_high_value", T0.plus(Duration.ofDays(10))).stale());
    }

    @Test
    void derivedMissingWhenAnyInputMissing() {
        store.ingest("u1", "spend_7d", 120, T0.plus(Duration.ofDays(9)));
        FeatureFreshness row = store.freshness("avg_txn_value", T0.plus(Duration.ofDays(10)));
        assertEquals(1, row.missing());
        assertEquals(FeatureFreshness.Status.MISSING, row.status());
    }

    @Test
    void missingBeatsStaleInPrecedence() {
        store.ingest("u1", "spend_7d", 120, T0);
        // spend stale, txn_count missing entirely: missing wins.
        assertEquals(1, store.freshness("avg_txn_value", T0.plus(Duration.ofDays(10))).missing());
    }

    @Test
    void failingTransformationIsUnavailableNotStale() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("broken", FeatureType.NUMERIC, 0),
                List.of("spend_7d"),
                inputs -> {
                    throw new IllegalStateException("boom");
                }));
        store.ingest("u1", "spend_7d", 120, T0.plus(Duration.ofDays(9)));
        FeatureFreshness row = store.freshness("broken", T0.plus(Duration.ofDays(10)));
        assertEquals(1, row.unavailable());
        assertEquals(List.of("u1"), row.unavailableEntityIds());
        assertEquals(FeatureFreshness.Status.UNAVAILABLE, row.status());
        assertTrue(row.summary().contains("unavailable=1"));
    }

    @Test
    void pinnedViewReportCoversViewOrderOnly() {
        store.registerView(new FeatureView("churn", 1, List.of("plan", "avg_txn_value")));
        store.registerView(new FeatureView("churn", 2,
                List.of("plan", "avg_txn_value", "txn_count_7d")));
        ingestPair("u1", T0.plus(Duration.ofDays(9)));
        store.ingest("u1", "plan", "pro", T0);
        FreshnessReport report = store.freshness("churn", 1, T0.plus(Duration.ofDays(10)));
        assertEquals("churn@v1", report.viewId());
        assertEquals(List.of("plan", "avg_txn_value"), report.featureNames());
        assertTrue(report.fullyFresh());
        assertTrue(report.summary().contains("for churn@v1"));
        assertThrows(IllegalArgumentException.class,
                () -> store.freshness("churn", 3, T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.freshness("nope", 1, T0));
    }

    @Test
    void alertsTripBelowThresholdWorstFirst() {
        ingestPair("u1", T0.plus(Duration.ofDays(9)));
        store.ingest("u2", "plan", "pro", T0.plus(Duration.ofDays(9)));
        FreshnessReport report = store.freshness(T0.plus(Duration.ofDays(10)));
        // plan 1/2 fresh; txn/spend/avg/is_high 1/2 fresh too, so a
        // 0.9 threshold alerts on all five, worst-first then by name.
        List<FeatureFreshness> alerts = report.alerts(0.9);
        assertEquals(5, alerts.size());
        assertEquals("avg_txn_value", alerts.get(0).featureName());
        assertFalse(report.healthy(0.9));
        assertTrue(report.healthy(0.5), "exactly at the threshold is not alerting");
        assertThrows(IllegalArgumentException.class, () -> report.alerts(1.1));
        assertThrows(IllegalArgumentException.class, () -> report.alerts(Double.NaN));
    }
}
