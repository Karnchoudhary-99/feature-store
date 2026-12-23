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

class DerivedFeatureStoreTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
    }

    private void ingestUser() {
        store.ingest("u1", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        store.ingest("u1", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        store.ingest("u1", "plan", "pro", T0);
    }

    @Test
    void derivedFeatureServesComputedFromInputs() {
        ingestUser();
        FeatureValue served = store.online("u1", "avg_txn_value", T0.plus(Duration.ofDays(5)))
                .orElseThrow();
        assertEquals(10.0, served.value());
        assertEquals(T0.plus(Duration.ofDays(2)), served.eventTime(),
                "timestamped by the newest input that fed it");
        assertTrue(store.isDerived("avg_txn_value"));
        assertFalse(store.isDerived("spend_7d"));
        assertEquals(List.of("avg_txn_value"), store.derivedNames());
        assertEquals(List.of("spend_7d", "txn_count_7d"),
                store.derivedFeature("avg_txn_value").orElseThrow().inputs());
        assertTrue(store.featureNames().contains("avg_txn_value"),
                "derived features join the same registry views read from");
    }

    @Test
    void derivedAsOfNeverSeesFutureInputs() {
        ingestUser();
        // Spend jumps on day 10; a training row dated day 5 must still
        // compute from the day-2 inputs, not leak the future spend.
        store.ingest("u1", "spend_7d", 1200, T0.plus(Duration.ofDays(10)));
        assertEquals(10.0, store.asOf("u1", "avg_txn_value", T0.plus(Duration.ofDays(5)))
                .orElseThrow().value());
        // Day 11: spend is fresh (day 10) but txn_count_7d is 9 days
        // old, past its 7-day TTL — no honest ratio exists.
        assertTrue(store.asOf("u1", "avg_txn_value", T0.plus(Duration.ofDays(11))).isEmpty());
    }

    @Test
    void missingOrStaleInputDefaultsTheDerivedFeature() {
        ingestUser();
        FeatureVector fresh = store.vector("u1", List.of("avg_txn_value"),
                T0.plus(Duration.ofDays(5)));
        assertEquals(10.0, fresh.get("avg_txn_value"));
        assertFalse(fresh.wasDefaulted("avg_txn_value"));

        // Inputs stale: the derived value is the declared default,
        // named as defaulted — never a ratio of substituted defaults.
        FeatureVector stale = store.vector("u1", List.of("avg_txn_value"),
                T0.plus(Duration.ofDays(20)));
        assertEquals(0.0, stale.get("avg_txn_value"));
        assertTrue(stale.wasDefaulted("avg_txn_value"));

        FeatureVector unknown = store.vector("nobody", List.of("avg_txn_value"),
                T0.plus(Duration.ofDays(5)));
        assertTrue(unknown.wasDefaulted("avg_txn_value"));
    }

    @Test
    void derivedFeaturesCannotBeIngestedDirectlyOrByBatch() {
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("u1", "avg_txn_value", 10, T0));
        BatchIngestResult result = store.ingestCsv("""
                entity_id,feature,value,event_time
                u1,avg_txn_value,10,2026-12-01T00:00:00Z
                u1,plan,pro,2026-12-01T00:00:00Z
                """);
        assertEquals(1, result.ingested());
        assertEquals(1, result.errors().size());
        assertTrue(result.errors().get(0).message().contains("derived"));
    }

    @Test
    void registrationRejectsUnknownInputsAndRedefinition() {
        assertThrows(IllegalArgumentException.class, () -> store.registerDerived(
                new DerivedFeature(new FeatureDef("x2", FeatureType.NUMERIC, 0),
                        List.of("nope"), inputs -> 1)));
        assertThrows(IllegalStateException.class, () -> store.registerDerived(
                new DerivedFeature(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"),
                        List.of("spend_7d"), inputs -> "pro")));
        assertThrows(IllegalStateException.class, () ->
                store.register(new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0)));
        // A refused registration leaves no trace.
        assertFalse(store.featureNames().contains("x2"));
    }

    @Test
    void derivedFeaturesCanFeedDerivedFeatures() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 50)));
        ingestUser();
        assertEquals(false, store.online("u1", "is_high_value", T0.plus(Duration.ofDays(5)))
                .orElseThrow().value());
        store.ingest("u1", "spend_7d", 1200, T0.plus(Duration.ofDays(4)));
        assertEquals(true, store.online("u1", "is_high_value", T0.plus(Duration.ofDays(5)))
                .orElseThrow().value());
        // latest() computes through the chain regardless of staleness.
        assertEquals(true, store.latest("u1", "is_high_value").orElseThrow().value());
        assertEquals(100.0, store.latest("u1", "avg_txn_value").orElseThrow().value());
    }

    @Test
    void badTransformationResultDefaultsInsteadOfFailingServing() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("broken", FeatureType.NUMERIC, -1),
                List.of("spend_7d"), inputs -> "not a number"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("exploding", FeatureType.NUMERIC, -1),
                List.of("spend_7d"), inputs -> {
                    throw new IllegalStateException("boom");
                }));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("infinite", FeatureType.NUMERIC, -1),
                List.of("spend_7d"), inputs -> Double.POSITIVE_INFINITY));
        ingestUser();
        FeatureVector vector = store.vector("u1",
                List.of("broken", "exploding", "infinite", "avg_txn_value"),
                T0.plus(Duration.ofDays(5)));
        assertEquals(-1.0, vector.get("broken"));
        assertEquals(-1.0, vector.get("exploding"));
        assertEquals(-1.0, vector.get("infinite"));
        assertTrue(vector.wasDefaulted("broken"));
        assertTrue(vector.wasDefaulted("exploding"));
        assertTrue(vector.wasDefaulted("infinite"));
        assertEquals(10.0, vector.get("avg_txn_value"),
                "one bad derivation must not take down the rest of the view");
    }

    @Test
    void zeroDenominatorDefaultsInsteadOfServingInfinity() {
        store.ingest("u1", "spend_7d", 0, T0);
        store.ingest("u1", "txn_count_7d", 0, T0);
        FeatureVector vector = store.vector("u1", List.of("avg_txn_value"), T0);
        assertEquals(0.0, vector.get("avg_txn_value"));
        assertTrue(vector.wasDefaulted("avg_txn_value"));
    }

    @Test
    void derivedFeaturesWorkInViewsAndTrainingSets() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("plan_tier", FeatureType.CATEGORICAL, "basic"),
                List.of("plan"),
                Transformations.mapCategory("plan",
                        Map.of("free", "basic", "pro", "premium"), "basic")));
        store.registerView(new FeatureView("churn", 1,
                List.of("plan_tier", "avg_txn_value")));
        ingestUser();
        store.ingest("u1", "spend_7d", 1200, T0.plus(Duration.ofDays(10)));

        FeatureVector pinned = store.vector("u1", "churn", 1, T0.plus(Duration.ofDays(5)));
        assertEquals("premium", pinned.get("plan_tier"));
        assertEquals(10.0, pinned.get("avg_txn_value"));

        TrainingSet training = store.trainingSet("churn", 1, List.of(
                new LabelledExample("u1", T0.plus(Duration.ofDays(5)), false),
                new LabelledExample("u1", T0.plus(Duration.ofDays(20)), true)));
        assertEquals(10.0, training.rows().get(0).features().get("avg_txn_value"),
                "the day-10 spend must not leak into the day-5 training row");
        assertTrue(training.rows().get(1).features().wasDefaulted("avg_txn_value"),
                "stale inputs default the derived feature in training too");
        assertEquals(1, training.defaultedCounts().get("avg_txn_value"));
    }
}
