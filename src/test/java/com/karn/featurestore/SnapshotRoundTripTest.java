package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SnapshotRoundTripTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DEC5 = DEC1.plus(Duration.ofDays(4));
    private static final Instant DEC20 = DEC1.plus(Duration.ofDays(19));

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "is_active"),
                "features the churn model was trained on"));
        store.registerView(new FeatureView("churn", 2,
                List.of("plan", "is_active", "txn_count_7d", "avg_txn_value")));
        // Ingested out of order on purpose: history, not arrival, is state.
        store.ingest("user-42", "plan", "pro", DEC1.plus(Duration.ofDays(10)));
        store.ingest("user-42", "plan", "free", DEC1);
        store.ingest("user-42", "txn_count_7d", 12, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "spend_7d", 120.5, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "is_active", true, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-7", "plan", "team \"quoted\" \\ plan\nline", DEC1);
    }

    private FeatureStore restored() {
        return StoreSnapshot.restore(StoreSnapshot.capture(store), Map.of(
                "avg_txn_value", Transformations.ratio("spend_7d", "txn_count_7d")));
    }

    @Test
    void roundTripPreservesDefinitionsViewsAndHistory() {
        FeatureStore back = restored();
        assertEquals(store.featureNames(), back.featureNames());
        assertEquals(store.derivedNames(), back.derivedNames());
        assertEquals(Duration.ofDays(7), back.definition("txn_count_7d").orElseThrow().ttl());
        assertEquals(null, back.definition("plan").orElseThrow().ttl());
        assertEquals("free", back.definition("plan").orElseThrow().defaultValue());
        assertEquals(List.of(1, 2), back.viewVersions("churn"));
        assertEquals("features the churn model was trained on",
                back.view("churn", 1).orElseThrow().description());
        assertEquals(List.of("plan", "is_active", "txn_count_7d", "avg_txn_value"),
                back.view("churn", 2).orElseThrow().features());
        // Point-in-time reads agree before and after: no leakage either way.
        assertEquals("free", back.asOf("user-42", "plan", DEC5).orElseThrow().value());
        assertEquals("pro", back.asOf("user-42", "plan", DEC20).orElseThrow().value());
        assertEquals(store.vector("user-42", "churn", 2, DEC5).values(),
                back.vector("user-42", "churn", 2, DEC5).values());
        assertEquals(store.vector("user-42", "churn", 2, DEC20).defaulted(),
                back.vector("user-42", "churn", 2, DEC20).defaulted());
    }

    @Test
    void derivedFeatureComputesAgainAfterRestore() {
        FeatureVector vector = restored().vector("user-42", List.of("avg_txn_value"), DEC5);
        assertEquals(120.5 / 12, vector.values().get("avg_txn_value"));
        assertTrue(vector.defaulted().isEmpty());
    }

    @Test
    void captureIsDeterministicAndSorted() {
        String first = StoreSnapshot.capture(store);
        assertEquals(first, StoreSnapshot.capture(store));
        assertEquals(first, StoreSnapshot.capture(restored()),
                "a restored store snapshots to the identical text");
        assertTrue(first.startsWith("{\"kind\":\"header\""));
        assertTrue(first.indexOf("\"entity_id\":\"user-42\"")
                < first.indexOf("\"entity_id\":\"user-7\""), "values sorted by entity");
    }

    @Test
    void statsCountEverySection() {
        assertEquals(new SnapshotStats(4, 1, 2, 6, 2), StoreSnapshot.stats(store));
    }

    @Test
    void escapingSurvivesTheRoundTrip() {
        assertEquals("team \"quoted\" \\ plan\nline",
                restored().latest("user-7", "plan").orElseThrow().value());
    }

    @Test
    void emptyStoreRoundTrips() {
        FeatureStore back = StoreSnapshot.restore(StoreSnapshot.capture(new FeatureStore()));
        assertTrue(back.featureNames().isEmpty());
        assertEquals(new SnapshotStats(0, 0, 0, 0, 0), StoreSnapshot.stats(back));
    }
}
