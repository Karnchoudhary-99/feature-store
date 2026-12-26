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

class AvailabilityTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
    }

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    @Test
    void partitionsWindowIntoFreshAndStale() {
        store.ingest("u1", "txn_count_7d", 5, day(2));
        FeatureAvailability row = store.availability("txn_count_7d", day(0), day(14));
        assertEquals(1, row.entities());
        assertEquals(Duration.ofDays(14), row.window());
        // Missing until day 2, fresh for its 7-day TTL, stale after.
        assertEquals(Duration.ofDays(2), row.missing());
        assertEquals(Duration.ofDays(7), row.fresh());
        assertEquals(Duration.ofDays(5), row.stale());
        assertEquals(Duration.ZERO, row.unavailable());
        assertEquals(0.5, row.availabilityRate(), 1e-9);
        assertEquals(12.0 / 14, row.presentRate(), 1e-9);
        // Two outages: before the value landed, after it aged out.
        assertEquals(2, row.gaps());
        assertEquals(Duration.ofDays(5), row.longestGap());
        assertEquals(0, row.fullyCovered());
        assertEquals(0, row.neverFresh());
        assertFalse(row.fullyAvailable());
    }

    @Test
    void outageThatRecoveredStillCounts() {
        // Fresh at both window ends, stale in the middle: a freshness
        // snapshot at either end reads perfect, availability does not.
        store.ingest("u1", "txn_count_7d", 5, day(0));
        store.ingest("u1", "txn_count_7d", 6, day(10));
        assertEquals(1, store.freshness("txn_count_7d", day(1)).fresh());
        assertEquals(1, store.freshness("txn_count_7d", day(11)).fresh());
        FeatureAvailability row = store.availability("txn_count_7d", day(0), day(14));
        assertEquals(Duration.ofDays(11), row.fresh());
        assertEquals(Duration.ofDays(3), row.stale());
        assertEquals(1, row.gaps());
        assertEquals(Duration.ofDays(3), row.longestGap());
    }

    @Test
    void preWindowValueCarriesInAndExpiresInside() {
        store.ingest("u1", "txn_count_7d", 5, day(0));
        FeatureAvailability row = store.availability("txn_count_7d", day(5), day(12));
        assertEquals(Duration.ofDays(2), row.fresh(), "fresh until day 7");
        assertEquals(Duration.ofDays(5), row.stale());
        assertEquals(Duration.ZERO, row.missing());
        assertEquals(1, row.gaps());
    }

    @Test
    void noTtlFeatureIsFreshFromFirstValueOn() {
        store.ingest("u1", "plan", "pro", day(3));
        store.ingest("u2", "txn_count_7d", 5, day(3));
        FeatureAvailability row = store.availability("plan", day(0), day(10));
        // u1 missing 3 days then fresh; u2 (known via another
        // feature) missing the whole window.
        assertEquals(2, row.entities());
        assertEquals(Duration.ofDays(7), row.fresh());
        assertEquals(Duration.ofDays(13), row.missing());
        assertEquals(1, row.neverFresh());
        assertEquals(2, row.gaps());
        assertEquals(Duration.ofDays(10), row.longestGap());
        // Worst first: u2 leads.
        assertEquals("u2", row.entityRows().get(0).entityId());
        assertTrue(row.entityRows().get(0).neverFresh());
        assertEquals("u1", row.entityRows().get(1).entityId());
    }

    @Test
    void futureValueDoesNotFlatterEarlierWindow() {
        store.ingest("u1", "txn_count_7d", 5, day(20));
        FeatureAvailability row = store.availability("txn_count_7d", day(0), day(10));
        assertEquals(Duration.ofDays(10), row.missing());
        assertEquals(Duration.ZERO, row.fresh());
        assertEquals(0.0, row.availabilityRate(), 1e-9);
        assertEquals(1, row.gaps());
        assertEquals(1, row.neverFresh());
    }

    @Test
    void fullyCoveredEntityHasNoGap() {
        store.ingest("u1", "txn_count_7d", 5, day(0));
        store.ingest("u1", "txn_count_7d", 6, day(6));
        FeatureAvailability row = store.availability("txn_count_7d", day(0), day(13));
        assertEquals(Duration.ofDays(13), row.fresh());
        assertEquals(0, row.gaps());
        assertEquals(Duration.ZERO, row.longestGap());
        assertEquals(1, row.fullyCovered());
        assertTrue(row.fullyAvailable());
        assertTrue(row.entityRows().get(0).fullyCovered());
    }

    @Test
    void agreesWithFreshnessInsideEachStretch() {
        store.ingest("u1", "txn_count_7d", 5, day(2));
        store.ingest("u2", "txn_count_7d", 5, day(0));
        // Day 1: u1 missing, u2 fresh. Day 5: both fresh.
        // Day 10: u1 stale (day-2 value aged out), u2 stale.
        for (long[] probe : new long[][] {{1, 1, 0, 1}, {5, 2, 0, 0}, {10, 0, 2, 0}}) {
            Instant at = day(probe[0]);
            FeatureFreshness snapshot = store.freshness("txn_count_7d", at);
            assertEquals(probe[1], snapshot.fresh());
            assertEquals(probe[2], snapshot.stale());
            assertEquals(probe[3], snapshot.missing());
            // A one-hour window inside the stretch partitions the
            // same way the snapshot buckets the entities.
            FeatureAvailability slice = store.availability(
                    "txn_count_7d", at, at.plus(Duration.ofHours(1)));
            assertEquals(Duration.ofHours(probe[1]), slice.fresh());
            assertEquals(Duration.ofHours(probe[2]), slice.stale());
            assertEquals(Duration.ofHours(probe[3]), slice.missing());
        }
    }

    @Test
    void refusesBadWindowsAndUnknownFeatures() {
        assertThrows(IllegalArgumentException.class,
                () -> store.availability("txn_count_7d", day(5), day(5)));
        assertThrows(IllegalArgumentException.class,
                () -> store.availability("txn_count_7d", day(6), day(5)));
        assertThrows(IllegalArgumentException.class,
                () -> store.availability("nope", day(0), day(1)));
        assertThrows(IllegalArgumentException.class,
                () -> store.availability(List.of(), day(0), day(1)));
        assertThrows(IllegalArgumentException.class,
                () -> store.availability(
                        List.of("plan", "plan"), day(0), day(1)));
    }

    @Test
    void emptyStoreReportsZeroAvailability() {
        AvailabilityReport report = store.availability(day(0), day(7));
        assertEquals(0, report.entities());
        assertEquals(List.of("txn_count_7d", "plan"), report.featureNames());
        assertEquals(0.0, report.meanAvailabilityRate(), 1e-9);
        assertFalse(report.fullyAvailable());
        assertEquals(2, report.alerts(0.9).size(),
                "no coverage is not coverage");
        assertTrue(report.alerts(0.0).isEmpty());
    }

    @Test
    void recordValidationRejectsInconsistentRows() {
        assertThrows(IllegalArgumentException.class, () -> new EntityAvailability(
                "u1", Duration.ofDays(7), Duration.ofDays(3), Duration.ZERO,
                Duration.ZERO, Duration.ZERO, 1, Duration.ofDays(4)));
        assertThrows(IllegalArgumentException.class, () -> new EntityAvailability(
                "u1", Duration.ofDays(7), Duration.ofDays(7), Duration.ZERO,
                Duration.ZERO, Duration.ZERO, 1, Duration.ZERO));
    }
}
