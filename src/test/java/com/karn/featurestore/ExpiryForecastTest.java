package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Expiry forecast for raw features: who is fresh now, who stops
 * being fresh inside the horizon, and the boundary rules that keep
 * the projection in agreement with freshness at the horizon end.
 */
class ExpiryForecastTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore seeded() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        // user-42: txn recorded Dec 3, expires Dec 10.
        store.ingest("user-42", "txn_count_7d", 12, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "plan", "pro", DEC1.plus(Duration.ofDays(2)));
        // user-43: txn recorded Dec 6, expires Dec 13.
        store.ingest("user-43", "txn_count_7d", 3, DEC1.plus(Duration.ofDays(5)));
        // user-44: known entity, no txn at all.
        store.ingest("user-44", "plan", "free", DEC1.plus(Duration.ofDays(5)));
        return store;
    }

    @Test
    void listsExpiringEntitiesSoonestFirstWithRemainingTime() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        FeatureExpiry row = store.expiry("txn_count_7d", dec7, Duration.ofDays(5));
        assertEquals(3, row.entities());
        assertEquals(2, row.fresh());
        assertEquals(1, row.defaulted());
        // Horizon [Dec 7, Dec 12): user-42 (expires Dec 10) is in,
        // user-43 (expires Dec 13) is not.
        assertEquals(1, row.expiring());
        assertEquals(0, row.neverExpires());
        ExpiringEntry entry = row.entries().get(0);
        assertEquals("user-42", entry.entityId());
        assertEquals("txn_count_7d", entry.limitingFeature());
        assertFalse(entry.derived());
        assertEquals(DEC1.plus(Duration.ofDays(2)), entry.eventTime());
        assertEquals(DEC1.plus(Duration.ofDays(9)), entry.expiresAt());
        assertEquals(Duration.ofDays(3), entry.remaining());
        assertEquals(1, row.projectedFresh());
        assertTrue(row.atRisk());
        assertEquals(DEC1.plus(Duration.ofDays(9)),
                row.earliestExpiry().orElseThrow());
    }

    @Test
    void widerHorizonCatchesBothSortedByExpiry() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        FeatureExpiry row = store.expiry("txn_count_7d", dec7, Duration.ofDays(30));
        assertEquals(2, row.expiring());
        assertEquals(List.of("user-42", "user-43"),
                row.entries().stream().map(ExpiringEntry::entityId).toList());
        assertEquals(0, row.projectedFresh());
        assertEquals(0.0, row.projectedFreshRate());
        assertEquals(1.0, row.expiringShareOfFresh());
    }

    @Test
    void expiryExactlyAtHorizonEndIsStillFreshAndNotCounted() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        // user-42 expires Dec 10, exactly three days after Dec 7:
        // still fresh at Dec 10, so a 3-day horizon excludes it and
        // the projection agrees with freshness at the horizon end.
        FeatureExpiry row = store.expiry("txn_count_7d", dec7, Duration.ofDays(3));
        assertEquals(0, row.expiring());
        assertEquals(2, row.projectedFresh());
        assertEquals(store.freshness("txn_count_7d", DEC1.plus(Duration.ofDays(9)))
                .fresh(), row.projectedFresh());
    }

    @Test
    void projectedFreshAgreesWithFreshnessAtHorizonEnd() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        for (long days : new long[] {0, 1, 3, 4, 6, 30}) {
            FeatureExpiry row =
                    store.expiry("txn_count_7d", dec7, Duration.ofDays(days));
            int freshThen = store.freshness(
                    "txn_count_7d", dec7.plus(Duration.ofDays(days))).fresh();
            assertEquals(freshThen, row.projectedFresh(),
                    "horizon " + days + "d");
        }
    }

    @Test
    void zeroHorizonExpiresNothingAndNegativeHorizonIsRefused() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        assertEquals(0, store.expiry("txn_count_7d", dec7, Duration.ZERO)
                .expiring());
        assertThrows(IllegalArgumentException.class,
                () -> store.expiry("txn_count_7d", dec7, Duration.ofDays(-1)));
        assertThrows(IllegalArgumentException.class,
                () -> store.expiryForecast(dec7, Duration.ofHours(-1)));
    }

    @Test
    void noTtlFeatureNeverExpires() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        FeatureExpiry row = store.expiry("plan", dec7, Duration.ofDays(365));
        assertEquals(2, row.fresh());
        assertEquals(2, row.neverExpires());
        assertEquals(0, row.expiring());
        assertFalse(row.atRisk());
        assertTrue(row.earliestExpiry().isEmpty());
        assertEquals(row.fresh(), row.projectedFresh());
    }

    @Test
    void alreadyStaleAndMissingAreDefaultedNeverExpiring() {
        FeatureStore store = seeded();
        Instant dec20 = DEC1.plus(Duration.ofDays(19));
        FeatureExpiry row = store.expiry("txn_count_7d", dec20, Duration.ofDays(30));
        assertEquals(0, row.fresh());
        assertEquals(3, row.defaulted());
        assertEquals(0, row.expiring());
        assertTrue(row.entries().isEmpty());
    }

    @Test
    void futureValueDoesNotRescueAnExpiringEntry() {
        FeatureStore store = seeded();
        // A refresh already recorded for Dec 9: point-in-time at
        // Dec 7 it is invisible, so the forecast still lists
        // user-42 expiring Dec 10 instead of being flattered by
        // data that has not landed.
        store.ingest("user-42", "txn_count_7d", 20, DEC1.plus(Duration.ofDays(8)));
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        FeatureExpiry row = store.expiry("txn_count_7d", dec7, Duration.ofDays(5));
        assertEquals(List.of("user-42"),
                row.entries().stream().map(ExpiringEntry::entityId).toList());
        assertEquals(DEC1.plus(Duration.ofDays(9)),
                row.entries().get(0).expiresAt());
    }

    @Test
    void wholeStoreForecastRollsUpAndAlerts() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        ExpiryForecast forecast = store.expiryForecast(dec7, Duration.ofDays(30));
        assertEquals(List.of("txn_count_7d", "plan"), forecast.featureNames());
        assertEquals("", forecast.viewId());
        assertEquals(3, forecast.entities());
        assertEquals(dec7.plus(Duration.ofDays(30)), forecast.horizonEnd());
        assertEquals(2, forecast.totalExpiring());
        assertEquals(List.of("txn_count_7d"),
                forecast.atRisk().stream().map(FeatureExpiry::featureName).toList());
        assertEquals(DEC1.plus(Duration.ofDays(9)),
                forecast.earliestExpiry().orElseThrow());
        assertEquals(List.of("user-42", "user-43"),
                forecast.soonestEntries().stream()
                        .map(ExpiringEntry::entityId).toList());
        // plan projects 2/3 fresh, txn projects 0: only txn alerts
        // at a 50% floor, both alert at 90%.
        assertEquals(List.of("txn_count_7d"),
                forecast.alerts(0.5).stream()
                        .map(FeatureExpiry::featureName).toList());
        assertEquals(2, forecast.alerts(0.9).size());
        assertFalse(forecast.healthy(0.5));
        assertTrue(forecast.healthy(0.0));
        assertThrows(IllegalArgumentException.class, () -> forecast.alerts(1.5));
        assertTrue(forecast.summary().contains("2 expiring"), forecast.summary());
    }

    @Test
    void unknownDuplicateAndEmptyFeatureListsAreRefused() {
        FeatureStore store = seeded();
        Instant dec7 = DEC1.plus(Duration.ofDays(6));
        assertThrows(IllegalArgumentException.class,
                () -> store.expiry("nope", dec7, Duration.ofDays(1)));
        assertThrows(IllegalArgumentException.class,
                () -> store.expiryForecast(List.of(), dec7, Duration.ofDays(1)));
        assertThrows(IllegalArgumentException.class,
                () -> store.expiryForecast(
                        List.of("plan", "plan"), dec7, Duration.ofDays(1)));
        assertThrows(IllegalArgumentException.class,
                () -> store.expiryForecast("churn", 1, dec7, Duration.ofDays(1)));
    }

    @Test
    void recordsRefuseInconsistentCounts() {
        assertThrows(IllegalArgumentException.class, () -> new FeatureExpiry(
                "plan", false, 3, 2, 0, 0, 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FeatureExpiry(
                "plan", false, 3, 2, 1, 0, 1, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ExpiryForecast(
                DEC1, Duration.ofDays(-1), "", 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ExpiringEntry(
                "user-42", "plan", false, "txn_count_7d",
                DEC1, DEC1.plus(Duration.ofDays(1)), Duration.ofDays(1)));
    }
}
