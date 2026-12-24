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

class ErasureTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.ingest("user-42", "plan", "free", T0);
        store.ingest("user-42", "plan", "pro", T0.plus(Duration.ofDays(10)));
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        store.ingest("user-42", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        store.ingest("user-7", "plan", "team", T0.plus(Duration.ofDays(3)));
    }

    @Test
    void erasingAnEntityRemovesEveryValueAndReportsWhatWent() {
        ErasureResult result = store.eraseEntity("user-42");
        assertTrue(result.existed());
        assertEquals(4, result.valuesRemoved());
        // Registration order, not ingestion order.
        assertEquals(List.of("txn_count_7d", "plan", "spend_7d"),
                result.featuresAffected());
        assertFalse(store.entityIds().contains("user-42"));
        assertTrue(store.latest("user-42", "plan").isEmpty());
        assertTrue(store.asOf("user-42", "plan", T0.plus(Duration.ofDays(20))).isEmpty());
    }

    @Test
    void otherEntitiesAndDefinitionsAreUntouched() {
        store.eraseEntity("user-42");
        assertEquals("team",
                store.latest("user-7", "plan").orElseThrow().value());
        assertEquals(List.of("txn_count_7d", "plan", "spend_7d", "avg_txn_value"),
                store.featureNames());
    }

    @Test
    void servingAfterErasureDefaultsVisiblyLikeAnUnknownEntity() {
        store.eraseEntity("user-42");
        FeatureVector vector = store.vector("user-42",
                List.of("plan", "txn_count_7d", "avg_txn_value"),
                T0.plus(Duration.ofDays(3)));
        assertEquals("free", vector.get("plan"));
        assertTrue(vector.wasDefaulted("plan"));
        assertTrue(vector.wasDefaulted("txn_count_7d"));
        // Derived over erased inputs is unavailable, never fabricated.
        assertTrue(vector.wasDefaulted("avg_txn_value"));
    }

    @Test
    void freshnessDenominatorsShrinkAfterErasure() {
        assertEquals(2, store.freshness("plan", T0.plus(Duration.ofDays(20))).entities());
        store.eraseEntity("user-42");
        FeatureFreshness plan = store.freshness("plan", T0.plus(Duration.ofDays(20)));
        assertEquals(1, plan.entities());
        assertEquals(1, plan.fresh());
    }

    @Test
    void aSnapshotAfterErasureCarriesNoTraceOfTheEntity() {
        store.eraseEntity("user-42");
        String snapshot = StoreSnapshot.capture(store);
        assertFalse(snapshot.contains("user-42"));
        assertTrue(snapshot.contains("user-7"));
        assertEquals(1, StoreSnapshot.stats(store).entities());
        assertEquals(1, StoreSnapshot.stats(store).values());
    }

    @Test
    void erasureIsIdempotentForUnknownAndAlreadyErasedEntities() {
        ErasureResult unknown = store.eraseEntity("user-99");
        assertFalse(unknown.existed());
        assertEquals(0, unknown.valuesRemoved());
        assertTrue(unknown.featuresAffected().isEmpty());

        store.eraseEntity("user-42");
        ErasureResult again = store.eraseEntity("user-42");
        assertFalse(again.existed());
        assertEquals(0, again.valuesRemoved());
    }

    @Test
    void ingestingAfterErasureStartsAFreshHistory() {
        store.eraseEntity("user-42");
        store.ingest("user-42", "plan", "free", T0.plus(Duration.ofDays(30)));
        assertTrue(store.entityIds().contains("user-42"));
        // The pre-erasure "pro" value does not come back.
        assertEquals("free", store.latest("user-42", "plan").orElseThrow().value());
        assertTrue(store.asOf("user-42", "plan", T0.plus(Duration.ofDays(20))).isEmpty());
    }

    @Test
    void erasingOneFeatureLeavesTheOthersIntact() {
        ErasureResult result = store.eraseEntityFeature("user-42", "plan");
        assertTrue(result.existed());
        assertEquals("plan", result.featureName());
        assertEquals(2, result.valuesRemoved());
        assertEquals(List.of("plan"), result.featuresAffected());
        assertTrue(store.latest("user-42", "plan").isEmpty());
        assertEquals(12.0,
                store.latest("user-42", "txn_count_7d").orElseThrow().value());
        assertTrue(store.entityIds().contains("user-42"));
    }

    @Test
    void erasingTheLastFeatureRemovesTheEntity() {
        store.eraseEntityFeature("user-7", "plan");
        assertFalse(store.entityIds().contains("user-7"));
        assertEquals(1, store.freshness("plan", T0.plus(Duration.ofDays(20))).entities());
    }

    @Test
    void perFeatureErasureIsIdempotentAndValidatesNames() {
        assertFalse(store.eraseEntityFeature("user-99", "plan").existed());
        assertFalse(store.eraseEntityFeature("user-7", "txn_count_7d").existed());
        store.eraseEntityFeature("user-42", "plan");
        assertFalse(store.eraseEntityFeature("user-42", "plan").existed());
        assertThrows(IllegalArgumentException.class,
                () -> store.eraseEntityFeature("user-42", "nope"));
    }

    @Test
    void erasingADerivedFeatureNamesItsInputsInstead() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.eraseEntityFeature("user-42", "avg_txn_value"));
        assertTrue(e.getMessage().contains("spend_7d"));
        // Erasing an input is the way: the derived value follows.
        store.eraseEntityFeature("user-42", "spend_7d");
        assertTrue(store.latest("user-42", "avg_txn_value").isEmpty());
    }

    @Test
    void blankOrNullEntityIdsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> store.eraseEntity("  "));
        assertThrows(NullPointerException.class, () -> store.eraseEntity(null));
    }
}
