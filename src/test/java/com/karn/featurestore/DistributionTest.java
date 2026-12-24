package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DistributionTest {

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
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
    }

    private Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    @Test
    void numericSummaryOverTheWindow() {
        for (int i = 1; i <= 4; i++) {
            store.ingest("u" + i, "txn_count_7d", i, day(i));
        }
        FeatureDistribution row = store.distribution("txn_count_7d", day(0), day(10));
        assertEquals(4, row.observations());
        assertEquals(4, row.entities());
        assertEquals(4, row.knownEntities());
        assertEquals(1.0, row.coverage(), 1e-9);
        assertEquals(0, row.unavailable());
        FeatureDistribution.NumericStats stats = row.numeric();
        assertEquals(1.0, stats.min(), 1e-9);
        assertEquals(4.0, stats.max(), 1e-9);
        assertEquals(2.5, stats.mean(), 1e-9);
        assertEquals(Math.sqrt(1.25), stats.stdDev(), 1e-9,
                "population stdDev: the window is the population");
        assertEquals(2.5, stats.median(), 1e-9);
        assertEquals(1.75, stats.p25(), 1e-9);
        assertEquals(3.25, stats.p75(), 1e-9);
        assertEquals(3.7, stats.p90(), 1e-9);
        assertEquals(1.5, stats.iqr(), 1e-9);
        assertTrue(row.categoryCounts().isEmpty());
    }

    @Test
    void windowIsFromInclusiveToExclusive() {
        store.ingest("u1", "txn_count_7d", 1, day(0));
        store.ingest("u1", "txn_count_7d", 2, day(5));
        store.ingest("u1", "txn_count_7d", 3, day(10));
        FeatureDistribution first = store.distribution("txn_count_7d", day(0), day(10));
        assertEquals(2, first.observations(), "the day-10 value belongs to the next window");
        assertEquals(1.5, first.numeric().mean(), 1e-9);
        assertEquals(1, first.entities());
        FeatureDistribution second = store.distribution("txn_count_7d", day(10), day(20));
        assertEquals(1, second.observations());
        assertEquals(3.0, second.numeric().mean(), 1e-9);
    }

    @Test
    void categoricalSharesAndTopCategory() {
        store.ingest("u1", "plan", "free", day(1));
        store.ingest("u2", "plan", "free", day(1));
        store.ingest("u3", "plan", "pro", day(2));
        store.ingest("u4", "plan", "team", day(2));
        FeatureDistribution row = store.distribution("plan", day(0), day(10));
        assertEquals(Map.of("free", 2, "pro", 1, "team", 1), row.categoryCounts());
        assertEquals(List.of("free", "pro", "team"),
                List.copyOf(row.categoryCounts().keySet()),
                "most frequent first, ties by name");
        assertEquals(0.5, row.categoryShares().get("free"), 1e-9);
        assertEquals(3, row.distinctCategories());
        assertEquals("free", row.topCategory().orElseThrow());
        assertEquals(0.5, row.topShare(), 1e-9);
        assertNull(row.numeric());
    }

    @Test
    void booleanCountsAsTrueFalseCategories() {
        store.ingest("u1", "is_active", true, day(1));
        store.ingest("u2", "is_active", true, day(1));
        store.ingest("u3", "is_active", false, day(1));
        FeatureDistribution row = store.distribution("is_active", day(0), day(10));
        assertEquals(Map.of("true", 2, "false", 1), row.categoryCounts());
        assertEquals(2.0 / 3, row.topShare(), 1e-9);
    }

    @Test
    void emptyWindowObservesNothingAndCoversNobody() {
        store.ingest("u1", "plan", "pro", day(1));
        FeatureDistribution row = store.distribution("txn_count_7d", day(0), day(10));
        assertFalse(row.observed());
        assertEquals(0, row.observations());
        assertEquals(0, row.entities());
        assertEquals(1, row.knownEntities(), "u1 was known, just never observed here");
        assertEquals(0.0, row.coverage(), 1e-9);
        assertNull(row.numeric());
        assertTrue(row.topCategory().isEmpty());
        assertEquals(0.0, row.topShare(), 1e-9);
    }

    @Test
    void coverageCountsOnlyEntitiesKnownBeforeTheWindowEnds() {
        store.ingest("early", "txn_count_7d", 5, day(1));
        store.ingest("silent", "plan", "pro", day(1));
        store.ingest("late", "txn_count_7d", 5, day(30));
        FeatureDistribution row = store.distribution("txn_count_7d", day(0), day(10));
        assertEquals(1, row.entities());
        assertEquals(2, row.knownEntities(),
                "'late' first appears after the window and is not counted against it");
        assertEquals(0.5, row.coverage(), 1e-9);
    }

    @Test
    void invalidWindowsAndFeaturesThrow() {
        assertThrows(IllegalArgumentException.class,
                () -> store.distribution("plan", day(10), day(10)));
        assertThrows(IllegalArgumentException.class,
                () -> store.distribution("plan", day(10), day(0)));
        assertThrows(IllegalArgumentException.class,
                () -> store.distribution("nope", day(0), day(10)));
        assertThrows(IllegalArgumentException.class,
                () -> store.distribution(List.of(), day(0), day(10)));
        assertThrows(IllegalArgumentException.class,
                () -> store.distribution(List.of("plan", "plan"), day(0), day(10)));
    }

    @Test
    void reportScopesMatchFreshness() {
        store.ingest("u1", "plan", "pro", day(1));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "is_active")));
        DistributionReport all = store.distribution(day(0), day(10));
        assertEquals(List.of("txn_count_7d", "spend_7d", "plan", "is_active"),
                all.featureNames());
        assertEquals("", all.viewId());
        assertEquals(List.of("txn_count_7d", "spend_7d", "is_active"),
                all.emptyFeatures().stream()
                        .map(FeatureDistribution::featureName).toList());
        DistributionReport pinned = store.distribution("churn", 1, day(0), day(10));
        assertEquals("churn@v1", pinned.viewId());
        assertEquals(List.of("plan", "is_active"), pinned.featureNames());
        assertEquals(1, pinned.feature("plan").orElseThrow().observations());
        assertTrue(pinned.feature("txn_count_7d").isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> store.distribution("churn", 9, day(0), day(10)));
    }

    @Test
    void derivedSampledAtInputUpdateInstants() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        // Both inputs land at the same instant: one sample, not two.
        store.ingest("u1", "spend_7d", 120, day(2));
        store.ingest("u1", "txn_count_7d", 12, day(2));
        // A later spend update re-samples with the still-fresh count.
        store.ingest("u1", "spend_7d", 240, day(4));
        FeatureDistribution row = store.distribution("avg_txn_value", day(0), day(10));
        assertTrue(row.derived());
        assertEquals(2, row.observations());
        assertEquals(15.0, row.numeric().mean(), 1e-9, "samples are 10 and 20");
        assertEquals(0, row.unavailable());
        assertEquals(1, row.entities());
    }

    @Test
    void derivedUnavailableInstantsAreCountedNotDropped() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        // Spend arrives before any count: that instant cannot compute.
        store.ingest("u1", "spend_7d", 120, day(1));
        store.ingest("u1", "txn_count_7d", 12, day(2));
        // Long after both inputs aged past their 7-day TTL, a fresh
        // spend update still cannot compute: the count is stale.
        store.ingest("u1", "spend_7d", 999, day(20));
        FeatureDistribution row = store.distribution("avg_txn_value", day(0), day(30));
        assertEquals(1, row.observations());
        assertEquals(10.0, row.numeric().mean(), 1e-9);
        assertEquals(2, row.unavailable());
    }

    @Test
    void derivedWithNoInputUpdateInWindowObservesNothing() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.ingest("u1", "spend_7d", 120, day(1));
        store.ingest("u1", "txn_count_7d", 12, day(1));
        FeatureDistribution row = store.distribution("avg_txn_value", day(5), day(10));
        assertEquals(0, row.observations(),
                "event-window semantics: no input update, no observation");
        assertEquals(0, row.unavailable());
        assertEquals(1, row.knownEntities());
    }

    @Test
    void chainedDerivedSamplesFromTransitiveLeaves() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 50)));
        store.ingest("u1", "spend_7d", 1200, day(2));
        store.ingest("u1", "txn_count_7d", 12, day(2));
        store.ingest("u2", "spend_7d", 120, day(2));
        store.ingest("u2", "txn_count_7d", 12, day(2));
        FeatureDistribution row = store.distribution("is_high_value", day(0), day(10));
        assertEquals(Map.of("true", 1, "false", 1), row.categoryCounts());
        assertEquals(2, row.entities());
    }
}
