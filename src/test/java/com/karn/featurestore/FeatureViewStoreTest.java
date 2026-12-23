package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FeatureViewStoreTest {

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
    void viewMayOnlyNameRegisteredFeatures() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                store.registerView(new FeatureView("churn", 1, List.of("plan", "nope"))));
        assertTrue(e.getMessage().contains("nope"));
        assertTrue(store.viewNames().isEmpty(), "a refused view leaves no trace");
    }

    @Test
    void versionsAreAppendOnly() {
        store.registerView(new FeatureView("churn", 1, List.of("plan")));
        store.registerView(new FeatureView("churn", 3, List.of("plan", "is_active")));
        assertThrows(IllegalStateException.class, () ->
                store.registerView(new FeatureView("churn", 3, List.of("plan"))));
        assertThrows(IllegalStateException.class, () ->
                store.registerView(new FeatureView("churn", 2, List.of("plan"))),
                "backfilling an older version under pinned consumers is refused");
        assertEquals(List.of(1, 3), store.viewVersions("churn"));
        assertEquals("churn@v3", store.view("churn").orElseThrow().id());
        assertEquals("churn@v1", store.view("churn", 1).orElseThrow().id());
        assertTrue(store.view("churn", 2).isEmpty());
        assertTrue(store.view("fraud").isEmpty());
        assertEquals(List.of(), store.views("fraud"));
        assertEquals(List.of("churn"), store.viewNames());
    }

    @Test
    void pinnedVersionKeepsServingItsOwnFeatureSet() {
        store.registerView(new FeatureView("churn", 1, List.of("plan", "is_active")));
        store.ingest("u1", "plan", "pro", T0);
        store.ingest("u1", "is_active", true, T0);
        store.ingest("u1", "txn_count_7d", 9, T0);
        // v2 published after the model pinned v1: v1 serving must not move.
        store.registerView(new FeatureView("churn", 2,
                List.of("txn_count_7d", "plan", "is_active")));

        FeatureVector pinned = store.vector("u1", "churn", 1, T0.plus(Duration.ofDays(1)));
        assertEquals(List.of("plan", "is_active"), List.copyOf(pinned.values().keySet()));
        assertEquals("pro", pinned.get("plan"));

        FeatureVector latest = store.vector("u1", store.view("churn").orElseThrow(),
                T0.plus(Duration.ofDays(1)));
        assertEquals(List.of("txn_count_7d", "plan", "is_active"),
                List.copyOf(latest.values().keySet()));
        assertEquals(9.0, latest.get("txn_count_7d"));
    }

    @Test
    void viewVectorDefaultsMissingAndStaleLikePlainVector() {
        store.registerView(new FeatureView("churn", 1, List.of("txn_count_7d", "plan")));
        store.ingest("u1", "txn_count_7d", 9, T0); // stale 30 days later
        FeatureVector vector = store.vector("u1", "churn", 1, T0.plus(Duration.ofDays(30)));
        assertEquals(0.0, vector.get("txn_count_7d"));
        assertEquals("free", vector.get("plan"));
        assertEquals(Set.of("txn_count_7d", "plan"), vector.defaulted());
    }

    @Test
    void pointInTimeViewVectorNeverLeaksTheFuture() {
        store.registerView(new FeatureView("churn", 1, List.of("plan", "txn_count_7d")));
        store.ingest("u1", "plan", "free", T0);
        store.ingest("u1", "plan", "pro", T0.plus(Duration.ofDays(10)));
        store.ingest("u1", "txn_count_7d", 4, T0.plus(Duration.ofDays(2)));

        FeatureVector trainingRow = store.vectorAsOf("u1", "churn", 1, T0.plus(Duration.ofDays(5)));
        assertEquals("free", trainingRow.get("plan"), "day-5 row must not see the day-10 upgrade");
        assertEquals(4.0, trainingRow.get("txn_count_7d"));

        // The list form shares the same assembly path.
        FeatureVector listRow = store.vectorAsOf("u1", List.of("plan"), T0.plus(Duration.ofDays(5)));
        assertEquals("free", listRow.get("plan"));
    }

    @Test
    void unknownPinnedViewThrowsWithPublishedVersions() {
        store.registerView(new FeatureView("churn", 1, List.of("plan")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.vector("u1", "churn", 9, T0));
        assertTrue(e.getMessage().contains("churn@v9"));
        assertTrue(e.getMessage().contains("[1]"));
        assertThrows(IllegalArgumentException.class,
                () -> store.vectorAsOf("u1", "fraud", 1, T0));
    }
}
