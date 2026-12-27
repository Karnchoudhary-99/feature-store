package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DerivedCohortTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
    }

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    private void user(String entity, double spend, double txn, Instant at) {
        store.ingest(entity, "spend_7d", spend, at);
        store.ingest(entity, "txn_count_7d", txn, at);
    }

    @Test
    void derivedPredicateMatchesOnComputedValue() {
        user("u1", 120, 12, day(1));  // avg 10
        user("u2", 30, 10, day(1));   // avg 3

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gte("avg_txn_value", 5)), day(2));

        assertEquals(List.of("u1"), result.entityIds());
        assertEquals(10.0,
                result.matches().get(0).values().get("avg_txn_value"));
    }

    @Test
    void staleInputExcludesEntityFromDerivedCohort() {
        user("u1", 120, 12, day(1));
        // Spend refreshes on day 9 but txn_count_7d is 8 days old,
        // past its TTL: no honest ratio exists at day 9, so u1 is
        // excluded — not matched on the derived default 0, and not
        // matched on the ratio its stale inputs would compute.
        store.ingest("u1", "spend_7d", 240, day(9));

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gte("avg_txn_value", 5)), day(9));

        assertEquals(List.of(), result.entityIds());
        assertEquals(0, result.evaluatedEntities());
        assertEquals(1, result.excludedEntities());
    }

    @Test
    void derivedAndRawPredicatesCombine() {
        user("u1", 120, 12, day(1));  // avg 10, spend 120
        user("u2", 60, 6, day(1));    // avg 10, spend 60

        CohortSearchResult result = store.cohortSearch(List.of(
                CohortPredicate.gte("avg_txn_value", 5),
                CohortPredicate.gte("spend_7d", 100)), day(2));

        assertEquals(List.of("u1"), result.entityIds());
    }
}
