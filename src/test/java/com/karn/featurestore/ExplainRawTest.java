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

/** Raw entries: fresh, stale, missing, and the TTL boundary. */
class ExplainRawTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "txn_count_7d")));
    }

    @Test
    void freshEntryNamesTheEventAgeAndExpiryBehindTheValue() {
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        FeatureExplanation entry = store.explain(
                "user-42", "txn_count_7d", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.FRESH, entry.status());
        assertFalse(entry.defaulted());
        assertEquals(12.0, entry.value());
        assertEquals(12.0, entry.observedValue());
        assertEquals(0.0, entry.defaultValue());
        assertEquals(T0.plus(Duration.ofDays(2)), entry.eventTime());
        assertEquals(Duration.ofDays(3), entry.age());
        assertEquals(Duration.ofDays(7), entry.ttl());
        assertEquals(T0.plus(Duration.ofDays(9)), entry.expiresAt());
        assertNull(entry.nextEventTime());
        assertFalse(entry.derived());
        assertTrue(entry.inputs().isEmpty());
        assertTrue(entry.detail().contains("inside the 7d TTL"), entry.detail());
    }

    @Test
    void exactlyOneTtlOldIsFreshAndOneSecondLaterIsStale() {
        store.ingest("user-42", "txn_count_7d", 12, T0);
        FeatureExplanation boundary = store.explain(
                "user-42", "txn_count_7d", T0.plus(Duration.ofDays(7)));
        assertEquals(ExplanationStatus.FRESH, boundary.status());
        assertEquals(T0.plus(Duration.ofDays(7)), boundary.expiresAt());

        FeatureExplanation stale = store.explain("user-42", "txn_count_7d",
                T0.plus(Duration.ofDays(7)).plusSeconds(1));
        assertEquals(ExplanationStatus.STALE, stale.status());
        assertTrue(stale.defaulted());
        // The substitute is served; the aged-out value is still named
        // as observed so the reader sees what the pipeline last sent.
        assertEquals(0.0, stale.value());
        assertEquals(12.0, stale.observedValue());
        assertEquals(T0, stale.eventTime());
        assertEquals(T0.plus(Duration.ofDays(7)), stale.expiresAt());
        assertTrue(stale.detail().contains("past the 7d TTL"), stale.detail());
    }

    @Test
    void missingEntryDistinguishesNeverRecordedFromFutureOnly() {
        FeatureExplanation never = store.explain(
                "user-99", "txn_count_7d", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.MISSING, never.status());
        assertEquals(0.0, never.value());
        assertNull(never.observedValue());
        assertNull(never.eventTime());
        assertNull(never.age());
        assertNull(never.expiresAt());
        assertNull(never.nextEventTime());
        assertTrue(never.detail().contains("no value recorded"), never.detail());

        // A future value exists but a point-in-time read must not see
        // it; the explanation proves it exists without showing it.
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(20)));
        FeatureExplanation futureOnly = store.explain(
                "user-42", "txn_count_7d", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.MISSING, futureOnly.status());
        assertEquals(0.0, futureOnly.value());
        assertNull(futureOnly.observedValue());
        assertEquals(T0.plus(Duration.ofDays(20)), futureOnly.nextEventTime());
        assertTrue(futureOnly.detail().contains("in the future"),
                futureOnly.detail());
    }

    @Test
    void noTtlFeatureNeverGoesStaleAndHasNoExpiry() {
        store.ingest("user-42", "plan", "pro", T0);
        FeatureExplanation entry = store.explain(
                "user-42", "plan", T0.plus(Duration.ofDays(365)));
        assertEquals(ExplanationStatus.FRESH, entry.status());
        assertEquals("pro", entry.value());
        assertNull(entry.ttl());
        assertNull(entry.expiresAt());
        assertTrue(entry.detail().contains("never goes stale"), entry.detail());
    }

    @Test
    void newestValueAtOrBeforeTheInstantIsTheOneExplained() {
        store.ingest("user-42", "plan", "free", T0);
        store.ingest("user-42", "plan", "pro", T0.plus(Duration.ofDays(10)));
        FeatureExplanation entry = store.explain(
                "user-42", "plan", T0.plus(Duration.ofDays(5)));
        assertEquals("free", entry.value());
        assertEquals(T0, entry.eventTime());
    }

    @Test
    void deprecatedFeatureStillServesButIsFlagged() {
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        store.deprecate("txn_count_7d", "superseded", null,
                T0.plus(Duration.ofDays(3)));
        FeatureExplanation entry = store.explain(
                "user-42", "txn_count_7d", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.FRESH, entry.status());
        assertEquals(12.0, entry.value());
        assertTrue(entry.deprecated());
    }

    @Test
    void wholeVectorKeepsServingOrderAndCountsObserved() {
        store.ingest("user-42", "plan", "pro", T0.plus(Duration.ofDays(10)));
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        VectorExplanation explanation = store.explain(
                "user-42", "churn", 1, T0.plus(Duration.ofDays(20)));
        assertEquals("churn@v1", explanation.viewId());
        assertEquals(List.of("plan", "txn_count_7d"), explanation.names());
        assertEquals(1, explanation.observedCount());
        assertFalse(explanation.fullyObserved());
        assertEquals(List.of("txn_count_7d"), explanation.defaultedNames());
        assertEquals(ExplanationStatus.STALE,
                explanation.entry("txn_count_7d").orElseThrow().status());
        assertTrue(explanation.entry("spend_7d").isEmpty());
        assertTrue(explanation.summary().contains("1/2 observed"),
                explanation.summary());
    }

    @Test
    void unknownEntityExplainsAsEveryEntryMissing() {
        VectorExplanation explanation = store.explain(
                "ghost", List.of("plan", "txn_count_7d"),
                T0.plus(Duration.ofDays(5)));
        assertEquals("", explanation.viewId());
        assertEquals(0, explanation.observedCount());
        assertEquals(List.of("plan", "txn_count_7d"),
                explanation.defaultedNames());
    }

    @Test
    void badRequestsAreRefusedNotExplainedAsMissing() {
        Instant at = T0.plus(Duration.ofDays(5));
        assertThrows(IllegalArgumentException.class,
                () -> store.explain("user-42", List.of(), at));
        assertThrows(IllegalArgumentException.class,
                () -> store.explain("user-42", List.of("plan", "plan"), at));
        assertThrows(IllegalArgumentException.class,
                () -> store.explain("user-42", List.of("plna"), at));
        assertThrows(IllegalArgumentException.class,
                () -> store.explain("user-42", "plna", at));
        assertThrows(IllegalArgumentException.class,
                () -> store.explain(" ", List.of("plan"), at));
        assertThrows(IllegalArgumentException.class,
                () -> store.explain("user-42", "churn", 9, at));
    }
}
