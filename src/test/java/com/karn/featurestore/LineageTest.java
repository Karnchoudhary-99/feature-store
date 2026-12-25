package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Lineage over a diamond graph: {@code spend_7d} feeds both
 * {@code avg_txn_value} and {@code log_spend}, which together feed
 * {@code value_score}; {@code is_high_value} also reads
 * {@code avg_txn_value}. Shared inputs must appear once, in
 * registration (topological) order.
 */
class LineageTest {

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("tenure_days", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("log_spend", FeatureType.NUMERIC, 0),
                List.of("spend_7d"),
                Transformations.log1p("spend_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("value_score", FeatureType.NUMERIC, 0),
                List.of("avg_txn_value", "log_spend"),
                Transformations.sum(List.of("avg_txn_value", "log_spend"))));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 50)));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "avg_txn_value")));
        store.registerView(new FeatureView(
                "churn", 2, List.of("plan", "avg_txn_value", "value_score")));
        store.registerView(new FeatureView("risk", 1, List.of("is_high_value", "tenure_days")));
    }

    @Test
    void rawFeatureHasNoInputsAndDepthZero() {
        FeatureLineage lineage = store.lineage("spend_7d");
        assertEquals("spend_7d", lineage.feature());
        assertFalse(lineage.derived());
        assertEquals(List.of(), lineage.directInputs());
        assertEquals(List.of(), lineage.transitiveInputs());
        assertEquals(List.of(), lineage.rawInputs());
        assertEquals(0, lineage.depth());
    }

    @Test
    void derivedFeatureNamesDirectInputsInDeclaredOrder() {
        FeatureLineage lineage = store.lineage("avg_txn_value");
        assertTrue(lineage.derived());
        assertEquals(List.of("spend_7d", "txn_count_7d"), lineage.directInputs());
        assertEquals(List.of("spend_7d", "txn_count_7d"), lineage.transitiveInputs());
        assertEquals(List.of("spend_7d", "txn_count_7d"), lineage.rawInputs());
        assertEquals(1, lineage.depth());
    }

    @Test
    void transitiveInputsCloseOverTheDiamondOnceInRegistrationOrder() {
        FeatureLineage lineage = store.lineage("value_score");
        assertEquals(List.of("avg_txn_value", "log_spend"), lineage.directInputs());
        // spend_7d is reachable through both branches; it appears
        // once, and every dependency precedes what reads it.
        assertEquals(
                List.of("spend_7d", "txn_count_7d", "avg_txn_value", "log_spend"),
                lineage.transitiveInputs());
        assertEquals(List.of("spend_7d", "txn_count_7d"), lineage.rawInputs(),
                "the ingested pipelines underneath, derived layers stripped");
        assertEquals(2, lineage.depth());
    }

    @Test
    void depthFollowsTheDeepestInputChain() {
        assertEquals(1, store.lineage("log_spend").depth());
        assertEquals(2, store.lineage("is_high_value").depth());
        assertEquals(0, store.lineage("plan").depth());
    }

    @Test
    void unknownFeatureIsAnErrorNeverAnEmptyLineage() {
        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, () -> store.lineage("nope"));
        assertTrue(error.getMessage().contains("unknown feature 'nope'"),
                error.getMessage());
    }

    @Test
    void lineageListsAreImmutable() {
        FeatureLineage lineage = store.lineage("value_score");
        assertThrows(UnsupportedOperationException.class,
                () -> lineage.transitiveInputs().add("plan"));
        assertThrows(UnsupportedOperationException.class,
                () -> lineage.directInputs().clear());
    }

    @Test
    void directAndTransitiveDependentsInRegistrationOrder() {
        FeatureLineage spend = store.lineage("spend_7d");
        assertEquals(List.of("avg_txn_value", "log_spend"), spend.directDependents());
        assertEquals(
                List.of("avg_txn_value", "log_spend", "value_score", "is_high_value"),
                spend.transitiveDependents());
        assertTrue(spend.hasDependents());

        FeatureLineage avg = store.lineage("avg_txn_value");
        assertEquals(List.of("value_score", "is_high_value"), avg.directDependents());
        assertEquals(avg.directDependents(), avg.transitiveDependents());
    }

    @Test
    void leafFeaturesHaveNoDependents() {
        assertFalse(store.lineage("value_score").hasDependents());
        assertEquals(List.of(), store.lineage("plan").transitiveDependents());
        assertEquals(List.of(), store.lineage("tenure_days").directDependents());
    }

    @Test
    void directViewsNameOnlyVersionsListingTheFeatureItself() {
        assertEquals(List.of("churn@v1", "churn@v2"),
                store.lineage("avg_txn_value").directViews().stream()
                        .map(FeatureLineage.ViewUse::id).toList());
        assertEquals(List.of(),
                store.lineage("spend_7d").directViews(),
                "no view names spend_7d itself");
        assertEquals(List.of("risk@v1"),
                store.lineage("tenure_days").directViews().stream()
                        .map(FeatureLineage.ViewUse::id).toList());
    }

    @Test
    void affectedViewsFollowImpactThroughDerivedFeatures() {
        FeatureLineage spend = store.lineage("spend_7d");
        assertEquals(List.of("churn@v1", "churn@v2", "risk@v1"),
                spend.affectedViewIds(),
                "every pinned view downstream of spend_7d, publication order");
        assertTrue(spend.hasAffectedViews());
        // The via features say how the impact arrives, in view order.
        assertEquals(List.of("avg_txn_value"),
                spend.affectedViews().get(0).viaFeatures());
        assertEquals(List.of("avg_txn_value", "value_score"),
                spend.affectedViews().get(1).viaFeatures());
        assertEquals(List.of("is_high_value"),
                spend.affectedViews().get(2).viaFeatures());
    }

    @Test
    void unaffectedFeatureReportsNoAffectedViews() {
        FeatureStore lonely = new FeatureStore();
        lonely.register(new FeatureDef("unused", FeatureType.NUMERIC, 0));
        FeatureLineage lineage = lonely.lineage("unused");
        assertFalse(lineage.hasAffectedViews());
        assertEquals(List.of(), lineage.affectedViewIds());
        assertFalse(lineage.hasDependents());
    }

    @Test
    void lineageIgnoresHistorySoErasureCannotRewriteIt() {
        store.ingest("u1", "spend_7d", 120,
                java.time.Instant.parse("2026-12-01T00:00:00Z"));
        FeatureLineage before = store.lineage("spend_7d");
        store.eraseEntity("u1");
        assertEquals(before, store.lineage("spend_7d"),
                "lineage is a function of the registry, not the data");
    }
}
