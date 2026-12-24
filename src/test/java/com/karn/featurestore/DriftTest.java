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

class DriftTest {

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

    /** Baseline window days [0,10), current window days [10,20). */
    private FeatureDrift drift(String feature) {
        return store.drift(feature, day(0), day(10), day(10), day(20));
    }

    @Test
    void identicalDistributionsAreStableWithZeroScores() {
        for (int i = 1; i <= 10; i++) {
            store.ingest("base-" + i, "txn_count_7d", i, day(1));
            store.ingest("cur-" + i, "txn_count_7d", i, day(11));
        }
        FeatureDrift row = drift("txn_count_7d");
        assertEquals(FeatureDrift.Status.STABLE, row.status());
        assertFalse(row.drifted());
        assertEquals(0.0, row.psi(), 1e-9);
        assertEquals(0.0, row.ksStatistic(), 1e-9);
        assertEquals(0.0, row.meanShift(), 1e-9);
        assertEquals(0.0, row.medianShift(), 1e-9);
        assertEquals(0.0, row.standardizedMeanShift(), 1e-9);
        assertNull(row.totalVariation());
        assertEquals(10, row.baseline().observations());
        assertEquals(10, row.current().observations());
    }

    @Test
    void shiftedNumericDistributionIsSignificant() {
        for (int i = 1; i <= 10; i++) {
            store.ingest("base-" + i, "txn_count_7d", i, day(1));
            store.ingest("cur-" + i, "txn_count_7d", i + 100, day(11));
        }
        FeatureDrift row = drift("txn_count_7d");
        assertEquals(FeatureDrift.Status.SIGNIFICANT, row.status());
        assertTrue(row.drifted());
        assertTrue(row.psi() >= FeatureDrift.SIGNIFICANT_PSI);
        assertEquals(1.0, row.ksStatistic(), 1e-9,
                "disjoint ranges: the CDFs separate completely");
        assertEquals(100.0, row.meanShift(), 1e-9);
        assertEquals(100.0, row.medianShift(), 1e-9);
        assertTrue(row.standardizedMeanShift() > 10,
                "a 100-point shift on a ~2.9 stdDev is an enormous effect");
    }

    @Test
    void constantBaselineMovingReadsAsDrift() {
        for (int i = 1; i <= 5; i++) {
            store.ingest("base-" + i, "txn_count_7d", 7, day(1));
            store.ingest("cur-" + i, "txn_count_7d", 7, day(11));
        }
        FeatureDrift same = drift("txn_count_7d");
        assertEquals(FeatureDrift.Status.STABLE, same.status());
        assertEquals(0.0, same.psi(), 1e-9);
        assertEquals(0.0, same.standardizedMeanShift(), 1e-9);

        store.ingest("cur-6", "txn_count_7d", 8, day(12));
        FeatureDrift moved = drift("txn_count_7d");
        assertTrue(moved.psi() > 0, "one value off a constant baseline is movement");
        assertTrue(moved.standardizedMeanShift() > 0,
                "current window now varies, so the effect size is defined");
    }

    @Test
    void constantWindowsAtDifferentValuesHaveUndefinedEffectSize() {
        for (int i = 1; i <= 5; i++) {
            store.ingest("base-" + i, "txn_count_7d", 7, day(1));
            store.ingest("cur-" + i, "txn_count_7d", 9, day(11));
        }
        FeatureDrift row = drift("txn_count_7d");
        assertEquals(FeatureDrift.Status.SIGNIFICANT, row.status());
        assertEquals(2.0, row.meanShift(), 1e-9);
        assertNull(row.standardizedMeanShift(),
                "both windows constant: the ratio is undefined, the shift says it");
        assertEquals(1.0, row.ksStatistic(), 1e-9);
    }

    @Test
    void categoricalMovementNamesNewAndGoneCategories() {
        store.ingest("u1", "plan", "free", day(1));
        store.ingest("u2", "plan", "free", day(1));
        store.ingest("u3", "plan", "pro", day(1));
        store.ingest("u4", "plan", "pro", day(1));
        store.ingest("u1", "plan", "pro", day(11));
        store.ingest("u2", "plan", "team", day(11));
        store.ingest("u3", "plan", "team", day(11));
        store.ingest("u4", "plan", "team", day(11));
        FeatureDrift row = drift("plan");
        assertEquals(List.of("team"), row.newCategories());
        assertEquals(List.of("free"), row.disappearedCategories());
        // Shares: free .5->0, pro .5->.25, team 0->.75.
        assertEquals(0.75, row.totalVariation(), 1e-9);
        assertEquals("team", row.largestShareShiftCategory());
        assertEquals(0.75, row.largestShareShift(), 1e-9);
        assertEquals(FeatureDrift.Status.SIGNIFICANT, row.status());
        assertNull(row.ksStatistic());
        assertNull(row.meanShift());
    }

    @Test
    void booleanDriftUsesTrueFalseShares() {
        for (int i = 1; i <= 4; i++) {
            store.ingest("base-" + i, "is_active", i <= 2, day(1));
            store.ingest("cur-" + i, "is_active", true, day(11));
        }
        FeatureDrift row = drift("is_active");
        assertEquals(0.5, row.totalVariation(), 1e-9);
        assertEquals(List.of("false"), row.disappearedCategories());
        assertTrue(row.newCategories().isEmpty());
        assertTrue(row.psi() > 0);
    }

    @Test
    void emptyWindowIsInsufficientDataNeverStable() {
        store.ingest("u1", "plan", "pro", day(1));
        FeatureDrift noCurrent = drift("plan");
        assertEquals(FeatureDrift.Status.INSUFFICIENT_DATA, noCurrent.status());
        assertNull(noCurrent.psi());
        assertNull(noCurrent.score());
        assertFalse(noCurrent.drifted());

        FeatureDrift noBaseline = store.drift("plan", day(20), day(30), day(0), day(10));
        assertEquals(FeatureDrift.Status.INSUFFICIENT_DATA, noBaseline.status());

        FeatureDrift neither = drift("txn_count_7d");
        assertEquals(FeatureDrift.Status.INSUFFICIENT_DATA, neither.status());
        assertNull(neither.ksStatistic());
    }

    @Test
    void reportAlertsIncludeInsufficientDataFirst() {
        for (int i = 1; i <= 10; i++) {
            store.ingest("base-" + i, "txn_count_7d", i, day(1));
            store.ingest("cur-" + i, "txn_count_7d", i + 100, day(11));
            store.ingest("base-" + i, "plan", i <= 5 ? "free" : "pro", day(1));
            store.ingest("cur-" + i, "plan", i <= 5 ? "free" : "pro", day(11));
        }
        DriftReport report = store.drift(day(0), day(10), day(10), day(20));
        assertEquals(List.of("txn_count_7d", "spend_7d", "plan", "is_active"),
                report.featureNames());
        assertEquals(List.of("txn_count_7d"),
                report.drifted().stream().map(FeatureDrift::featureName).toList());
        assertEquals(List.of("spend_7d", "is_active"),
                report.insufficientData().stream()
                        .map(FeatureDrift::featureName).toList());
        assertEquals(List.of("is_active", "spend_7d", "txn_count_7d"),
                report.alerts(FeatureDrift.MODERATE_PSI).stream()
                        .map(FeatureDrift::featureName).toList(),
                "unjudgeable first, then the shifted feature; stable plan stays quiet");
        assertFalse(report.healthy(FeatureDrift.MODERATE_PSI));
        assertThrows(IllegalArgumentException.class, () -> report.alerts(-1));
    }

    @Test
    void reportScopesAndWindowValidation() {
        store.ingest("u1", "plan", "pro", day(1));
        store.ingest("u1", "plan", "pro", day(11));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "is_active")));
        DriftReport pinned = store.drift("churn", 1, day(0), day(10), day(10), day(20));
        assertEquals("churn@v1", pinned.viewId());
        assertEquals(List.of("plan", "is_active"), pinned.featureNames());
        assertEquals(FeatureDrift.Status.STABLE,
                pinned.feature("plan").orElseThrow().status());
        assertThrows(IllegalArgumentException.class,
                () -> store.drift("churn", 9, day(0), day(10), day(10), day(20)));
        assertThrows(IllegalArgumentException.class,
                () -> store.drift("plan", day(10), day(10), day(10), day(20)));
        assertThrows(IllegalArgumentException.class,
                () -> store.drift("plan", day(0), day(10), day(20), day(10)));
        assertThrows(IllegalArgumentException.class,
                () -> store.drift(List.of("plan", "plan"),
                        day(0), day(10), day(10), day(20)));
        assertThrows(IllegalArgumentException.class,
                () -> store.drift("nope", day(0), day(10), day(10), day(20)));
    }

    @Test
    void derivedDriftFollowsItsInputs() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        for (int i = 1; i <= 5; i++) {
            store.ingest("base-" + i, "spend_7d", 100, day(1));
            store.ingest("base-" + i, "txn_count_7d", 10, day(1));
            store.ingest("cur-" + i, "spend_7d", 500, day(11));
            store.ingest("cur-" + i, "txn_count_7d", 10, day(11));
        }
        FeatureDrift row = drift("avg_txn_value");
        assertTrue(row.derived());
        assertEquals(40.0, row.meanShift(), 1e-9, "avg value 10 -> 50");
        assertEquals(FeatureDrift.Status.SIGNIFICANT, row.status());
    }
}
