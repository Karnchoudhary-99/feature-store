package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConstraintDerivedTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        // Average transaction value is declared sane only up to 500;
        // a computation beyond that means bad input data, not a real
        // feature value.
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0,
                        ValueConstraints.range(0.0, 500.0)),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        return store;
    }

    @Test
    void inDomainDerivedValueServes() {
        FeatureStore store = store();
        store.ingest("u1", "spend_7d", 120, T0);
        store.ingest("u1", "txn_count_7d", 12, T0);
        FeatureVector vector = store.vector("u1", List.of("avg_txn_value"), T0);
        assertEquals(10.0, vector.values().get("avg_txn_value"));
        assertTrue(vector.defaulted().isEmpty());
    }

    @Test
    void outOfDomainDerivedValueDefaultsVisibly() {
        FeatureStore store = store();
        store.ingest("u1", "spend_7d", 1_000_000, T0);
        store.ingest("u1", "txn_count_7d", 1, T0);
        FeatureVector vector = store.vector("u1", List.of("avg_txn_value"), T0);
        assertEquals(0.0, vector.values().get("avg_txn_value"));
        assertEquals(java.util.Set.of("avg_txn_value"), vector.defaulted());
        // Point-in-time reads agree: training sees the same default.
        FeatureVector training = store.vectorAsOf("u1", List.of("avg_txn_value"), T0);
        assertEquals(vector.values(), training.values());
        assertEquals(vector.defaulted(), training.defaulted());
    }
}
