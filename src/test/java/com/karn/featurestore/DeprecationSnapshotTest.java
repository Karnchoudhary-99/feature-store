package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Deprecations in snapshots: written after the values (the order
 * they happened), counted in the closing line only when present,
 * and restored whole — a view naming a deprecated feature and
 * history ingested while it was active both survive the round
 * trip, and ingestion is refused again afterwards.
 */
class DeprecationSnapshotTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DEC20 = Instant.parse("2026-12-20T00:00:00Z");

    private FeatureStore storeWithDeprecation() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "txn_count_7d")));
        store.ingest("user-42", "txn_count_7d", 7, DEC1);
        store.deprecate("txn_count_7d", "superseded by the 28-day window",
                "txn_count_28d", DEC20);
        return store;
    }

    @Test
    void roundTripRestoresDeprecationViewAndHistory() {
        String snapshot = StoreSnapshot.capture(storeWithDeprecation());
        assertTrue(snapshot.contains("\"kind\":\"deprecation\""));
        assertTrue(snapshot.contains("\"deprecated\":1"));

        FeatureStore restored = StoreSnapshot.restore(snapshot);
        assertTrue(restored.isDeprecated("txn_count_7d"));
        FeatureDeprecation deprecation = restored.deprecation("txn_count_7d").orElseThrow();
        assertEquals("superseded by the 28-day window", deprecation.reason());
        assertEquals("txn_count_28d", deprecation.replacement());
        assertEquals(DEC20, deprecation.deprecatedAt());
        // The pinned view and the pre-retirement history came back…
        assertEquals(7.0, restored.vector("user-42", "churn", 1, DEC20)
                .values().get("txn_count_7d"));
        // …and the retirement bites again immediately.
        assertThrows(IllegalArgumentException.class,
                () -> restored.ingest("user-42", "txn_count_7d", 9, DEC20));
        assertEquals(snapshot, StoreSnapshot.capture(restored));
    }

    @Test
    void noDeprecationsKeepsTheOldSnapshotShape() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        String snapshot = StoreSnapshot.capture(store);
        assertFalse(snapshot.contains("deprecation"));
        assertFalse(snapshot.contains("\"deprecated\""));
        assertFalse(StoreSnapshot.restore(snapshot).isDeprecated("plan"));
    }

    @Test
    void replacementChainRestoresInRecordedOrder() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("a", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("b", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("c", FeatureType.NUMERIC, 0));
        store.deprecate("a", "use b", "b", DEC1);
        store.deprecate("b", "use c instead", "c", DEC20);
        FeatureStore restored = StoreSnapshot.restore(StoreSnapshot.capture(store));
        assertEquals("b", restored.deprecation("a").orElseThrow().replacement());
        assertEquals("c", restored.deprecation("b").orElseThrow().replacement());
        assertEquals(List.of("c"), restored.activeFeatureNames());
    }

    @Test
    void deprecatedDerivedFeatureRoundTrips() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.deprecate("avg_txn_value", "replaced by value_score", null, DEC20);
        FeatureStore restored = StoreSnapshot.restore(
                StoreSnapshot.capture(store),
                Map.of("avg_txn_value",
                        Transformations.ratio("spend_7d", "txn_count_7d")));
        assertTrue(restored.isDeprecated("avg_txn_value"));
        assertEquals(null, restored.deprecation("avg_txn_value").orElseThrow().replacement());
    }

    @Test
    void closingCountMismatchIsCorruption() {
        String snapshot = StoreSnapshot.capture(storeWithDeprecation())
                .replace("\"deprecated\":1", "\"deprecated\":2");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(e.getMessage().contains("deprecated count"));
    }

    @Test
    void deprecationForUnknownFeatureIsCorruptionWithLineNumber() {
        String snapshot = StoreSnapshot.capture(storeWithDeprecation())
                .replace("\"feature\":\"txn_count_7d\",\"reason\"",
                        "\"feature\":\"nope\",\"reason\"");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(e.getMessage().startsWith("snapshot line "));
        assertTrue(e.getMessage().contains("unknown feature 'nope'"));
    }

    @Test
    void duplicateDeprecationLineIsCorruption() {
        String snapshot = StoreSnapshot.capture(storeWithDeprecation());
        String line = snapshot.lines()
                .filter(l -> l.contains("\"kind\":\"deprecation\""))
                .findFirst().orElseThrow();
        String duplicated = snapshot.replace(line, line + "\n" + line)
                .replace("\"deprecated\":1", "\"deprecated\":2");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(duplicated));
        assertTrue(e.getMessage().contains("already deprecated"));
    }
}
