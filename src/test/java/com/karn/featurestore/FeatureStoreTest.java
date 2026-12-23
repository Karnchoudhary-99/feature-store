package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FeatureStoreTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
    }

    @Test
    void definitionsAreImmutable() {
        assertThrows(IllegalStateException.class, () ->
                store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "pro")));
        assertEquals(List.of("txn_count_7d", "plan", "is_active"), store.featureNames());
    }

    @Test
    void ingestValidatesTypeAndFeature() {
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("u1", "txn_count_7d", "many", T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest("u1", "nope", 1, T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.ingest(" ", "plan", "pro", T0));
        store.ingest("u1", "txn_count_7d", 5, T0);
        assertEquals(5.0, store.latest("u1", "txn_count_7d").orElseThrow().value());
    }

    @Test
    void onlineServesLatestWithinTtlAndStaleAfter() {
        store.ingest("u1", "txn_count_7d", 5, T0);
        assertTrue(store.online("u1", "txn_count_7d", T0.plus(Duration.ofDays(7))).isPresent(),
                "exactly one TTL old is still fresh");
        assertTrue(store.online("u1", "txn_count_7d",
                T0.plus(Duration.ofDays(7)).plusSeconds(1)).isEmpty());
        // No TTL: never stale.
        store.ingest("u1", "plan", "pro", T0);
        assertEquals("pro",
                store.online("u1", "plan", T0.plus(Duration.ofDays(3650))).orElseThrow().value());
    }

    @Test
    void asOfNeverSeesTheFuture() {
        store.ingest("u1", "plan", "free", T0);
        store.ingest("u1", "plan", "pro", T0.plus(Duration.ofDays(10)));
        // Training row dated day 5 must see "free", not the day-10 upgrade.
        assertEquals("free",
                store.asOf("u1", "plan", T0.plus(Duration.ofDays(5))).orElseThrow().value());
        assertEquals("pro",
                store.asOf("u1", "plan", T0.plus(Duration.ofDays(10))).orElseThrow().value());
        assertTrue(store.asOf("u1", "plan", T0.minusSeconds(1)).isEmpty());
    }

    @Test
    void asOfAppliesTtlAsOfThatInstant() {
        store.ingest("u1", "txn_count_7d", 5, T0);
        assertTrue(store.asOf("u1", "txn_count_7d", T0.plus(Duration.ofDays(8))).isEmpty(),
                "a value already stale at the training instant must not be served");
    }

    @Test
    void outOfOrderIngestionLandsAtEventTime() {
        store.ingest("u1", "plan", "pro", T0.plus(Duration.ofDays(10)));
        store.ingest("u1", "plan", "free", T0); // late-arriving older value
        assertEquals("pro", store.latest("u1", "plan").orElseThrow().value());
        assertEquals("free",
                store.asOf("u1", "plan", T0.plus(Duration.ofDays(5))).orElseThrow().value());
    }

    @Test
    void sameInstantIngestionReplaces() {
        store.ingest("u1", "plan", "free", T0);
        store.ingest("u1", "plan", "pro", T0);
        assertEquals("pro", store.latest("u1", "plan").orElseThrow().value());
    }

    @Test
    void vectorSubstitutesDefaultsAndNamesThem() {
        store.ingest("u1", "plan", "pro", T0);
        store.ingest("u1", "txn_count_7d", 9, T0); // stale by serving time
        FeatureVector vector = store.vector("u1",
                List.of("plan", "txn_count_7d", "is_active"),
                T0.plus(Duration.ofDays(30)));
        assertEquals("pro", vector.get("plan"));
        assertEquals(0.0, vector.get("txn_count_7d"));
        assertEquals(false, vector.get("is_active"));
        assertEquals(java.util.Set.of("txn_count_7d", "is_active"), vector.defaulted());
        assertTrue(vector.wasDefaulted("is_active"));
    }

    @Test
    void vectorRejectsUnknownFeature() {
        assertThrows(IllegalArgumentException.class,
                () -> store.vector("u1", List.of("plan", "nope"), T0));
    }

    @Test
    void unknownEntityServesDefaults() {
        FeatureVector vector = store.vector("ghost", List.of("plan"), T0);
        assertEquals("free", vector.get("plan"));
        assertTrue(store.latest("ghost", "plan").isEmpty());
        assertTrue(store.entityIds().isEmpty());
    }
}
