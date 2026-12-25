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
 * New dependence on a deprecated feature is refused — a new view
 * version naming it, a new derived feature reading it — while
 * dependence that already exists (a published view version, a
 * derived feature built earlier) keeps working for its pinned
 * consumers.
 */
class DeprecationDependenceTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DEC20 = Instant.parse("2026-12-20T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef(
                "spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(30)));
        store.register(new FeatureDef(
                "txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(30)));
        store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "txn_count_7d")));
        store.ingest("user-42", "spend_7d", 700, DEC1);
        store.ingest("user-42", "txn_count_7d", 7, DEC1);
        store.deprecate("txn_count_7d", "superseded by the 28-day window",
                "txn_count_28d", DEC20);
    }

    @Test
    void newViewVersionNamingDeprecatedFeatureIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.registerView(
                        new FeatureView("churn", 2, List.of("plan", "txn_count_7d"))));
        assertTrue(e.getMessage().contains("names deprecated feature 'txn_count_7d'"));
        assertTrue(e.getMessage().contains("use 'txn_count_28d' instead"));
        // Nothing was published under v2.
        assertEquals(List.of(1), store.viewVersions("churn"));
    }

    @Test
    void newViewVersionOnTheReplacementPublishes() {
        store.registerView(new FeatureView("churn", 2, List.of("plan", "txn_count_28d")));
        assertEquals(List.of(1, 2), store.viewVersions("churn"));
    }

    @Test
    void alreadyPublishedViewKeepsServingItsPinnedModel() {
        FeatureVector vector = store.vector("user-42", "churn", 1, DEC20);
        assertEquals(7.0, vector.values().get("txn_count_7d"));
    }

    @Test
    void newDerivedFeatureReadingDeprecatedInputIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.registerDerived(new DerivedFeature(
                        new FeatureDef("txn_rate", FeatureType.NUMERIC, 0),
                        List.of("txn_count_7d"),
                        Transformations.log1p("txn_count_7d"))));
        assertTrue(e.getMessage().contains("reads deprecated input 'txn_count_7d'"));
        assertTrue(store.definition("txn_rate").isEmpty());
    }

    @Test
    void existingDerivedFeatureKeepsComputing() {
        // avg_txn_value was built on txn_count_7d before retirement;
        // it reads the history that is still there.
        assertEquals(100.0, store.online("user-42", "avg_txn_value", DEC20)
                .orElseThrow().value());
    }

    @Test
    void deprecatedDerivedFeatureCannotJoinNewViews() {
        store.deprecate("avg_txn_value", "replaced by value_score", null, DEC20);
        assertThrows(IllegalArgumentException.class,
                () -> store.registerView(
                        new FeatureView("risk", 1, List.of("avg_txn_value"))));
        // But it still computes for whoever already reads it.
        assertEquals(100.0, store.online("user-42", "avg_txn_value", DEC20)
                .orElseThrow().value());
    }
}
