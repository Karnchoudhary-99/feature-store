package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Derived entries: the input explanations carry the cause, and the
 * whole explanation agrees with serving and freshness by
 * construction.
 */
class ExplainDerivedTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 50)));
    }

    @Test
    void freshDerivedExplainsItsInputsAndLimitingExpiry() {
        store.ingest("user-42", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(4)));
        FeatureExplanation entry = store.explain(
                "user-42", "avg_txn_value", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.FRESH, entry.status());
        assertEquals(10.0, entry.value());
        assertEquals(10.0, entry.observedValue());
        assertTrue(entry.derived());
        assertNull(entry.ttl());
        // Timestamped by the newest input, like asOf; expiry is the
        // earliest input expiry — spend_7d ages out first.
        assertEquals(T0.plus(Duration.ofDays(4)), entry.eventTime());
        assertEquals(Duration.ofDays(1), entry.age());
        assertEquals(T0.plus(Duration.ofDays(9)), entry.expiresAt());
        assertEquals(List.of("spend_7d", "txn_count_7d"),
                entry.inputs().stream().map(FeatureExplanation::feature).toList());
        assertTrue(entry.blockingInputs().isEmpty());
        assertTrue(entry.detail().contains("2 fresh input(s)"), entry.detail());
    }

    @Test
    void staleInputIsNamedAndNothingIsFabricated() {
        store.ingest("user-42", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(10)));
        FeatureExplanation entry = store.explain(
                "user-42", "avg_txn_value", T0.plus(Duration.ofDays(12)));
        assertEquals(ExplanationStatus.STALE, entry.status());
        assertEquals(0.0, entry.value());
        assertNull(entry.observedValue());
        assertNull(entry.eventTime());
        assertEquals(List.of("spend_7d"),
                entry.blockingInputs().stream()
                        .map(FeatureExplanation::feature).toList());
        assertTrue(entry.detail().contains("spend_7d (stale)"), entry.detail());
        // The blocking input's own explanation says when it aged out.
        FeatureExplanation spend = entry.inputs().get(0);
        assertEquals(T0.plus(Duration.ofDays(9)), spend.expiresAt());
        assertEquals(ExplanationStatus.FRESH, entry.inputs().get(1).status());
    }

    @Test
    void missingInputOutranksStaleLikeTheFreshnessBuckets() {
        store.ingest("user-42", "spend_7d", 120, T0);
        // txn_count_7d never ingested; spend_7d stale by day 20.
        FeatureExplanation entry = store.explain(
                "user-42", "avg_txn_value", T0.plus(Duration.ofDays(20)));
        assertEquals(ExplanationStatus.MISSING, entry.status());
        assertNull(entry.expiresAt());
        assertEquals(2, entry.blockingInputs().size());
        assertTrue(entry.detail().contains("txn_count_7d (missing)"),
                entry.detail());
        assertTrue(entry.detail().contains("spend_7d (stale)"), entry.detail());
    }

    @Test
    void transformationFailureIsUnavailableWithTheReason() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("broken_ratio", FeatureType.NUMERIC, -1),
                List.of("spend_7d"),
                inputs -> {
                    throw new IllegalStateException("denominator feed down");
                }));
        store.ingest("user-42", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        FeatureExplanation entry = store.explain(
                "user-42", "broken_ratio", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.UNAVAILABLE, entry.status());
        assertEquals(-1.0, entry.value());
        assertNull(entry.observedValue());
        assertTrue(entry.blockingInputs().isEmpty());
        assertTrue(entry.detail().contains("denominator feed down"),
                entry.detail());
        // Serving agrees: defaulted, not fatal.
        assertTrue(store.vector("user-42", List.of("broken_ratio"),
                T0.plus(Duration.ofDays(5))).wasDefaulted("broken_ratio"));
    }

    @Test
    void outOfDomainResultIsUnavailableNotServed() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("capped_spend", FeatureType.NUMERIC, 0, null,
                        ValueConstraints.atMost(100)),
                List.of("spend_7d"),
                inputs -> ((Number) inputs.get("spend_7d")).doubleValue() * 2));
        store.ingest("user-42", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        FeatureExplanation entry = store.explain(
                "user-42", "capped_spend", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.UNAVAILABLE, entry.status());
        assertEquals(0.0, entry.value());
        assertFalse(entry.detail().isBlank());
    }

    @Test
    void nestedDerivedCarriesTheWholeCulpritChain() {
        store.ingest("user-42", "spend_7d", 1200, T0.plus(Duration.ofDays(2)));
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        FeatureExplanation fresh = store.explain(
                "user-42", "is_high_value", T0.plus(Duration.ofDays(5)));
        assertEquals(ExplanationStatus.FRESH, fresh.status());
        assertEquals(true, fresh.value());

        FeatureExplanation stale = store.explain(
                "user-42", "is_high_value", T0.plus(Duration.ofDays(20)));
        assertEquals(ExplanationStatus.STALE, stale.status());
        assertEquals(false, stale.value());
        FeatureExplanation avg = stale.inputs().get(0);
        assertEquals("avg_txn_value", avg.feature());
        assertEquals(ExplanationStatus.STALE, avg.status());
        assertEquals(2, avg.blockingInputs().size());
    }

    @Test
    void explanationVectorIsIdenticalToTheServedVector() {
        store.ingest("user-42", "plan", "pro", T0.plus(Duration.ofDays(10)));
        store.ingest("user-42", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        List<String> names = List.of(
                "plan", "txn_count_7d", "avg_txn_value", "is_high_value");
        for (int day : List.of(1, 5, 9, 10, 20)) {
            Instant at = T0.plus(Duration.ofDays(day));
            VectorExplanation explanation = store.explain("user-42", names, at);
            FeatureVector served = store.vector("user-42", names, at);
            assertEquals(served.values(), explanation.vector().values(),
                    "values at day " + day);
            assertEquals(served.defaulted(), explanation.vector().defaulted(),
                    "defaulted at day " + day);
            assertEquals(served.names(), explanation.names());
        }
    }

    @Test
    void statusesMatchTheFreshnessBucketsAtTheSameInstant() {
        store.ingest("fresh-user", "spend_7d", 10, T0.plus(Duration.ofDays(9)));
        store.ingest("fresh-user", "txn_count_7d", 1, T0.plus(Duration.ofDays(9)));
        store.ingest("stale-user", "spend_7d", 10, T0);
        store.ingest("stale-user", "txn_count_7d", 1, T0);
        store.ingest("other-user", "plan", "pro", T0.plus(Duration.ofDays(9)));
        Instant at = T0.plus(Duration.ofDays(10));
        FeatureFreshness row = store.freshness("avg_txn_value", at);
        assertEquals(1, row.fresh());
        assertEquals(1, row.stale());
        assertEquals(1, row.missing());
        assertEquals(ExplanationStatus.FRESH,
                store.explain("fresh-user", "avg_txn_value", at).status());
        assertEquals(ExplanationStatus.STALE,
                store.explain("stale-user", "avg_txn_value", at).status());
        assertEquals(ExplanationStatus.MISSING,
                store.explain("other-user", "avg_txn_value", at).status());
        assertEquals(row.staleEntityIds(), List.of("stale-user"));
        assertEquals(row.missingEntityIds(), List.of("other-user"));
    }
}
