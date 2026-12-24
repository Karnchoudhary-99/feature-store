package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FreshnessTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
    }

    @Test
    void bucketsEveryKnownEntityExactlyOnce() {
        store.ingest("fresh-user", "txn_count_7d", 5, T0.plus(Duration.ofDays(9)));
        store.ingest("stale-user", "txn_count_7d", 5, T0);
        store.ingest("other-feature", "plan", "pro", T0.plus(Duration.ofDays(9)));
        FeatureFreshness row = store.freshness("txn_count_7d", T0.plus(Duration.ofDays(10)));
        assertEquals(3, row.entities());
        assertEquals(1, row.fresh());
        assertEquals(1, row.stale());
        assertEquals(1, row.missing());
        assertEquals(0, row.unavailable());
        assertEquals(List.of("stale-user"), row.staleEntityIds());
        assertEquals(List.of("other-feature"), row.missingEntityIds());
        assertEquals(FeatureFreshness.Status.PARTIAL, row.status());
        assertEquals(1.0 / 3, row.freshRate(), 1e-9);
        assertEquals(2.0 / 3, row.presentRate(), 1e-9);
        assertEquals(2, row.defaulted());
    }

    @Test
    void exactlyOneTtlOldIsFreshAndOneSecondLaterIsStale() {
        store.ingest("u1", "txn_count_7d", 5, T0);
        assertEquals(1, store.freshness("txn_count_7d", T0.plus(Duration.ofDays(7))).fresh());
        FeatureFreshness later = store.freshness("txn_count_7d",
                T0.plus(Duration.ofDays(7)).plusSeconds(1));
        assertEquals(1, later.stale());
        assertEquals(FeatureFreshness.Status.STALE, later.status());
    }

    @Test
    void futureValuesAreInvisibleAndPastReportsRebuild() {
        store.ingest("u1", "txn_count_7d", 5, T0.plus(Duration.ofDays(20)));
        FeatureFreshness before = store.freshness("txn_count_7d", T0.plus(Duration.ofDays(10)));
        assertEquals(1, before.missing(), "a future value must not flatter the report");
        assertNull(before.newestEventTime());
        assertEquals(FeatureFreshness.Status.MISSING, before.status());
        // The incident question: was it already stale back then?
        store.ingest("u2", "txn_count_7d", 5, T0);
        assertEquals(1, store.freshness("txn_count_7d", T0.plus(Duration.ofDays(3))).fresh());
        assertEquals(1, store.freshness("txn_count_7d", T0.plus(Duration.ofDays(10))).stale());
    }

    @Test
    void noTtlNeverGoesStale() {
        store.ingest("u1", "plan", "pro", T0);
        FeatureFreshness row = store.freshness("plan", T0.plus(Duration.ofDays(3650)));
        assertEquals(1, row.fresh());
        assertEquals(FeatureFreshness.Status.FRESH, row.status());
        assertNull(row.ttl());
        assertEquals(Duration.ofDays(3650), row.maxAge());
    }

    @Test
    void emptyStoreIsEmptyNotCovered() {
        FreshnessReport report = store.freshness(T0);
        assertEquals(0, report.entities());
        assertEquals(List.of("txn_count_7d", "plan"), report.featureNames());
        FeatureFreshness row = report.feature("plan").orElseThrow();
        assertEquals(FeatureFreshness.Status.EMPTY, row.status());
        assertEquals(0.0, row.freshRate());
        assertFalse(report.fullyFresh());
        assertEquals(2, report.alerts(0.9).size(), "no coverage trips the alert");
        assertTrue(report.alerts(0.0).isEmpty());
    }

    @Test
    void eventTimesAndAgesDescribePresentValues() {
        store.ingest("a", "txn_count_7d", 1, T0);
        store.ingest("b", "txn_count_7d", 1, T0.plus(Duration.ofDays(2)));
        store.ingest("c", "txn_count_7d", 1, T0.plus(Duration.ofDays(4)));
        store.ingest("d", "txn_count_7d", 1, T0.plus(Duration.ofDays(6)));
        FeatureFreshness row = store.freshness("txn_count_7d", T0.plus(Duration.ofDays(10)));
        assertEquals(T0, row.oldestEventTime());
        assertEquals(T0.plus(Duration.ofDays(6)), row.newestEventTime());
        assertEquals(Duration.ofDays(10), row.maxAge());
        // Ages 10, 8, 6, 4 days: median is the mean of 6 and 8.
        assertEquals(Duration.ofDays(7), row.medianAge());
    }

    @Test
    void freshBucketAgreesWithServing() {
        store.ingest("u1", "txn_count_7d", 5, T0.plus(Duration.ofDays(9)));
        store.ingest("u2", "txn_count_7d", 5, T0);
        store.ingest("u3", "plan", "pro", T0);
        Instant at = T0.plus(Duration.ofDays(10));
        long served = store.entityIds().stream()
                .filter(id -> store.asOf(id, "txn_count_7d", at).isPresent())
                .count();
        assertEquals(served, store.freshness("txn_count_7d", at).fresh());
    }

    @Test
    void reportOrderWorstFirstAndSummary() {
        store.ingest("u1", "plan", "pro", T0);
        FreshnessReport report = store.freshness(T0.plus(Duration.ofDays(1)));
        assertEquals(List.of("txn_count_7d", "plan"), report.featureNames(),
                "registration order in the report");
        assertEquals("txn_count_7d", report.worstFirst().get(0).featureName());
        assertEquals(0.5, report.meanFreshRate(), 1e-9);
        assertTrue(report.summary().contains("txn_count_7d: MISSING"));
        assertEquals(1, report.missingFeatures().size());
        assertTrue(report.staleFeatures().isEmpty());
    }

    @Test
    void unknownDuplicateAndEmptyRequestsThrow() {
        assertThrows(IllegalArgumentException.class, () -> store.freshness("nope", T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.freshness(List.of("plan", "plan"), T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.freshness(List.of(), T0));
        assertThrows(IllegalArgumentException.class,
                () -> store.freshness(List.of("plan", "nope"), T0));
    }

    @Test
    void rowValidationRejectsInconsistentCounts() {
        assertThrows(IllegalArgumentException.class, () -> new FeatureFreshness(
                "plan", false, null, 2, 1, 0, 0, 0,
                T0, T0, Duration.ZERO, Duration.ZERO,
                List.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FeatureFreshness(
                "plan", false, null, 1, 0, 1, 0, 0,
                T0, T0, Duration.ZERO, Duration.ZERO,
                List.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FreshnessReport(
                T0, "", 3, List.of(store.freshness("plan", T0))));
    }
}
