package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Expiry forecast for derived features: the expiry is inherited
 * from the inputs, and the entry names the raw input to refresh —
 * through a chain, not just one level.
 */
class DerivedExpiryTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DEC7 = DEC1.plus(Duration.ofDays(6));

    private FeatureStore seeded() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 5)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_paid_plan", FeatureType.BOOLEAN, false),
                List.of("plan"),
                inputs -> !"free".equals(inputs.get("plan"))));
        // spend recorded Dec 3 (expires Dec 10), txn Dec 6 (expires
        // Dec 13): spend is the limiting input for the derived pair.
        store.ingest("user-42", "spend_7d", 120, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "txn_count_7d", 12, DEC1.plus(Duration.ofDays(5)));
        store.ingest("user-42", "plan", "pro", DEC1.plus(Duration.ofDays(2)));
        return store;
    }

    @Test
    void derivedExpiryNamesTheLimitingRawInput() {
        FeatureStore store = seeded();
        FeatureExpiry row = store.expiry("avg_txn_value", DEC7, Duration.ofDays(5));
        assertTrue(row.derived());
        assertEquals(1, row.fresh());
        assertEquals(1, row.expiring());
        ExpiringEntry entry = row.entries().get(0);
        assertEquals("spend_7d", entry.limitingFeature());
        assertEquals(DEC1.plus(Duration.ofDays(2)), entry.eventTime());
        assertEquals(DEC1.plus(Duration.ofDays(9)), entry.expiresAt());
        assertEquals(Duration.ofDays(3), entry.remaining());
        assertTrue(entry.summary().contains("limited by spend_7d"),
                entry.summary());
    }

    @Test
    void chainedDerivedStillNamesTheRawInput() {
        FeatureStore store = seeded();
        FeatureExpiry row = store.expiry("is_high_value", DEC7, Duration.ofDays(5));
        assertEquals(1, row.expiring());
        assertEquals("spend_7d", row.entries().get(0).limitingFeature());
        assertEquals(DEC1.plus(Duration.ofDays(9)),
                row.entries().get(0).expiresAt());
    }

    @Test
    void refreshingTheLimitingInputMovesTheDerivedExpiry() {
        FeatureStore store = seeded();
        store.ingest("user-42", "spend_7d", 200, DEC7);
        // Now txn (expires Dec 13) limits instead of spend (Dec 14).
        FeatureExpiry row = store.expiry("avg_txn_value", DEC7, Duration.ofDays(5));
        assertEquals(0, row.expiring());
        FeatureExpiry wider =
                store.expiry("avg_txn_value", DEC7, Duration.ofDays(10));
        assertEquals(1, wider.expiring());
        assertEquals("txn_count_7d", wider.entries().get(0).limitingFeature());
        assertEquals(DEC1.plus(Duration.ofDays(12)),
                wider.entries().get(0).expiresAt());
    }

    @Test
    void derivedFromNoTtlInputNeverExpires() {
        FeatureStore store = seeded();
        FeatureExpiry row = store.expiry("is_paid_plan", DEC7, Duration.ofDays(365));
        assertEquals(1, row.fresh());
        assertEquals(1, row.neverExpires());
        assertEquals(0, row.expiring());
    }

    @Test
    void unavailableDerivedIsDefaultedNeverExpiring() {
        FeatureStore store = seeded();
        store.registerDerived(new DerivedFeature(
                new FeatureDef("broken", FeatureType.NUMERIC, 0),
                List.of("spend_7d"),
                inputs -> {
                    throw new IllegalStateException("boom");
                }));
        FeatureExpiry row = store.expiry("broken", DEC7, Duration.ofDays(30));
        assertEquals(0, row.fresh());
        assertEquals(1, row.defaulted());
        assertEquals(0, row.expiring());
        assertTrue(row.entries().isEmpty());
    }

    @Test
    void viewScopedForecastKeepsViewOrderAndPin() {
        FeatureStore store = seeded();
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "avg_txn_value")));
        store.registerView(new FeatureView("churn", 2,
                List.of("plan", "avg_txn_value", "spend_7d")));
        ExpiryForecast pinned =
                store.expiryForecast("churn", 1, DEC7, Duration.ofDays(5));
        assertEquals("churn@v1", pinned.viewId());
        assertEquals(List.of("plan", "avg_txn_value"), pinned.featureNames());
        assertEquals(1, pinned.totalExpiring());
        ExpiryForecast latest = store.expiryForecast(
                store.view("churn").orElseThrow(), DEC7, Duration.ofDays(5));
        assertEquals("churn@v2", latest.viewId());
        // avg_txn_value and spend_7d both expire Dec 10 for user-42;
        // soonest-first ties break by feature name.
        assertEquals(List.of("avg_txn_value", "spend_7d"),
                latest.soonestEntries().stream()
                        .map(ExpiringEntry::feature).toList());
    }
}
