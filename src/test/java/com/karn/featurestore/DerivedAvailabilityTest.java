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

class DerivedAvailabilityTest {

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

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    @Test
    void derivedInheritsInputWindows() {
        store.ingest("u1", "spend_7d", 120, day(0));
        store.ingest("u1", "txn_count_7d", 12, day(3));
        FeatureAvailability row = store.availability("avg_txn_value", day(0), day(14));
        assertTrue(row.derived());
        // Missing until txn lands (day 3), fresh until spend ages
        // out (day 7), stale after — txn alone cannot keep it fresh.
        assertEquals(Duration.ofDays(3), row.missing());
        assertEquals(Duration.ofDays(4), row.fresh());
        assertEquals(Duration.ofDays(7), row.stale());
        assertEquals(2, row.gaps());
        assertEquals(Duration.ofDays(7), row.longestGap());
        // The chain inherits the same partition.
        FeatureAvailability chained =
                store.availability("is_high_value", day(0), day(14));
        assertEquals(row.fresh(), chained.fresh());
        assertEquals(row.stale(), chained.stale());
        assertEquals(row.missing(), chained.missing());
    }

    @Test
    void missingTurningStaleIsOneGap() {
        // spend lands day 0 and ages out day 7; txn only lands day 9.
        // Before day 9 an input is missing, after it the other is
        // stale — serving defaulted throughout, so one 10-day gap.
        store.ingest("u1", "spend_7d", 120, day(0));
        store.ingest("u1", "txn_count_7d", 12, day(9));
        FeatureAvailability row = store.availability("avg_txn_value", day(0), day(10));
        assertEquals(Duration.ofDays(9), row.missing());
        assertEquals(Duration.ofDays(1), row.stale());
        assertEquals(Duration.ZERO, row.fresh());
        assertEquals(1, row.gaps());
        assertEquals(Duration.ofDays(10), row.longestGap());
        assertEquals(1, row.neverFresh());
    }

    @Test
    void unavailableTimeIsItsOwnBucket() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("broken", FeatureType.NUMERIC, 0),
                List.of("spend_7d"),
                inputs -> {
                    throw new IllegalStateException("boom");
                }));
        store.ingest("u1", "spend_7d", 120, day(2));
        FeatureAvailability row = store.availability("broken", day(0), day(14));
        // Missing until spend lands, unavailable while it is fresh
        // (day 2–9), stale once it ages out.
        assertEquals(Duration.ofDays(2), row.missing());
        assertEquals(Duration.ofDays(7), row.unavailable());
        assertEquals(Duration.ofDays(5), row.stale());
        assertEquals(Duration.ZERO, row.fresh());
        assertEquals(1, row.gaps(), "never fresh: one gap, three reasons");
    }

    @Test
    void scopesToViewPinListAndWholeStore() {
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "avg_txn_value"), "churn model"));
        store.ingest("u1", "plan", "pro", day(0));
        store.ingest("u1", "spend_7d", 120, day(0));
        store.ingest("u1", "txn_count_7d", 12, day(0));

        AvailabilityReport pinned = store.availability("churn", 1, day(0), day(14));
        assertEquals("churn@v1", pinned.viewId());
        assertEquals(List.of("plan", "avg_txn_value"), pinned.featureNames());
        assertEquals(Duration.ofDays(14), pinned.window());
        assertTrue(pinned.feature("plan").orElseThrow().fullyAvailable());
        assertEquals(0.5, pinned.feature("avg_txn_value").orElseThrow()
                .availabilityRate(), 1e-9);
        assertEquals(0.75, pinned.meanAvailabilityRate(), 1e-9);
        assertFalse(pinned.fullyAvailable());
        assertEquals(List.of("avg_txn_value"),
                pinned.alerts(0.9).stream()
                        .map(FeatureAvailability::featureName).toList());
        assertTrue(pinned.healthy(0.5), "exactly at threshold is not alerting");
        assertEquals(1, pinned.totalGaps());
        assertEquals(Duration.ofDays(7), pinned.longestGap());
        assertEquals(List.of("avg_txn_value", "plan"),
                pinned.worstFirst().stream()
                        .map(FeatureAvailability::featureName).toList());

        AvailabilityReport adHoc = store.availability(
                List.of("avg_txn_value"), day(0), day(14));
        assertEquals("", adHoc.viewId());
        assertEquals(1, adHoc.features().size());

        AvailabilityReport whole = store.availability(day(0), day(14));
        assertEquals(store.featureNames(), whole.featureNames());

        assertThrows(IllegalArgumentException.class,
                () -> store.availability("churn", 2, day(0), day(14)));
        assertThrows(IllegalArgumentException.class, () -> pinned.alerts(1.5));
        assertThrows(IllegalArgumentException.class,
                () -> pinned.alerts(Double.NaN));
    }
}
