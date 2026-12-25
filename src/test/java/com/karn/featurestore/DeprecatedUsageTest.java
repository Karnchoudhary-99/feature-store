package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The retirement checklist: which published view versions still
 * depend on each deprecated feature — directly, or through a
 * derived feature a view names — and which deprecated features
 * nothing published reads any more.
 */
class DeprecatedUsageTest {

    private static final Instant AT = Instant.parse("2026-12-20T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("legacy_score", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerView(new FeatureView("churn", 1, List.of("plan")));
        store.registerView(new FeatureView(
                "churn", 2, List.of("plan", "txn_count_7d", "avg_txn_value")));
        store.registerView(new FeatureView("risk", 1, List.of("avg_txn_value")));
    }

    @Test
    void nothingDeprecatedMeansAnEmptyChecklist() {
        assertEquals(List.of(), store.deprecatedUsage());
    }

    @Test
    void directAndDerivedDependenceAreBothNamed() {
        store.deprecate("txn_count_7d", "superseded", "txn_count_28d", AT);
        List<DeprecatedFeatureUsage> usage = store.deprecatedUsage();
        assertEquals(1, usage.size());
        DeprecatedFeatureUsage entry = usage.get(0);
        assertEquals("txn_count_7d", entry.feature());
        assertTrue(entry.stillInUse());
        // churn@v2 names it directly; risk@v1 only through
        // avg_txn_value — both would change if it disappeared.
        assertEquals(List.of("churn@v2"), entry.directViews().stream()
                .map(FeatureLineage.ViewUse::id).toList());
        assertEquals(List.of("churn@v2", "risk@v1"), entry.affectedViewIds());
        assertTrue(entry.summary().contains("still used by [churn@v2, risk@v1]"));
    }

    @Test
    void unusedDeprecatedFeatureIsFullyRetired() {
        store.deprecate("legacy_score", "pipeline retired", null, AT);
        DeprecatedFeatureUsage entry = store.deprecatedUsage().get(0);
        assertFalse(entry.stillInUse());
        assertEquals(List.of(), entry.affectedViewIds());
        assertTrue(entry.summary().contains("fully retired"));
    }

    @Test
    void checklistFollowsDeprecationOrderAndReactivation() {
        store.deprecate("legacy_score", "pipeline retired", null, AT);
        store.deprecate("txn_count_7d", "superseded", "txn_count_28d", AT);
        assertEquals(List.of("legacy_score", "txn_count_7d"),
                store.deprecatedUsage().stream()
                        .map(DeprecatedFeatureUsage::feature).toList());
        store.reactivate("legacy_score");
        assertEquals(List.of("txn_count_7d"),
                store.deprecatedUsage().stream()
                        .map(DeprecatedFeatureUsage::feature).toList());
    }
}
