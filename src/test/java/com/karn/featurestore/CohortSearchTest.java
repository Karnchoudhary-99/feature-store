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

class CohortSearchTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
    }

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    private void user(String entity, double spend, String plan, Instant at) {
        store.ingest(entity, "spend_7d", spend, at);
        store.ingest(entity, "plan", plan, at);
    }

    @Test
    void numericPredicateMatchesFreshValuesInEntityOrder() {
        user("u3", 50, "pro", day(1));
        user("u1", 10, "free", day(1));
        user("u2", 30, "pro", day(1));

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gte("spend_7d", 30)), day(2));

        assertEquals(List.of("u2", "u3"), result.entityIds());
        assertEquals(3, result.knownEntities());
        assertEquals(3, result.evaluatedEntities());
        assertEquals(0, result.excludedEntities());
        assertEquals(2, result.totalMatches());
        assertFalse(result.truncated());
        assertEquals(30.0, result.matches().get(0).values().get("spend_7d"));
        assertEquals(2.0 / 3.0, result.matchedRate(), 1e-12);
    }

    @Test
    void predicatesCombineWithAndAcrossTypes() {
        user("u1", 50, "pro", day(1));
        user("u2", 50, "free", day(1));
        user("u3", 10, "pro", day(1));
        store.ingest("u1", "is_active", true, day(1));
        store.ingest("u2", "is_active", true, day(1));
        store.ingest("u3", "is_active", true, day(1));

        CohortSearchResult result = store.cohortSearch(List.of(
                CohortPredicate.gte("spend_7d", 30),
                CohortPredicate.eq("plan", "pro"),
                CohortPredicate.eq("is_active", true)), day(2));

        assertEquals(List.of("u1"), result.entityIds());
        assertEquals(List.of("spend_7d", "plan", "is_active"),
                List.copyOf(result.matches().get(0).values().keySet()));
    }

    @Test
    void twoPredicatesOnOneFeatureBoundARange() {
        user("u1", 10, "pro", day(1));
        user("u2", 30, "pro", day(1));
        user("u3", 100, "pro", day(1));

        CohortSearchResult result = store.cohortSearch(List.of(
                CohortPredicate.gte("spend_7d", 30),
                CohortPredicate.lt("spend_7d", 100)), day(2));

        assertEquals(List.of("u2"), result.entityIds());
        // The bounded feature appears once in the match values.
        assertEquals(1, result.matches().get(0).values().size());
    }

    @Test
    void defaultNeverMatchesEvenWhenItSatisfiesThePredicate() {
        // u1 is known (plan ingested) but has no spend value, so
        // serving substitutes the default 0 — which satisfies
        // spend_7d = 0. It must still not match.
        store.ingest("u1", "plan", "pro", day(1));
        user("u2", 0, "pro", day(1));

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.eq("spend_7d", 0)), day(2));

        assertEquals(List.of("u2"), result.entityIds());
        assertEquals(1, result.evaluatedEntities());
        assertEquals(1, result.excludedEntities());
    }

    @Test
    void staleAndFutureValuesAreExcludedNotMatched() {
        user("u1", 50, "pro", day(0));   // stale by day 8 (TTL 7d)
        user("u2", 50, "pro", day(9));   // future at day 8
        user("u3", 50, "pro", day(7));   // fresh at day 8

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gte("spend_7d", 30)), day(8));

        assertEquals(List.of("u3"), result.entityIds());
        assertEquals(1, result.evaluatedEntities());
        assertEquals(2, result.excludedEntities());
    }

    @Test
    void exactlyOneTtlOldIsStillFreshAndMatches() {
        user("u1", 50, "pro", day(1));

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gte("spend_7d", 30)), day(8));

        assertEquals(List.of("u1"), result.entityIds());
    }

    @Test
    void limitCapsShownMatchesButCountsEveryMatch() {
        user("u1", 50, "pro", day(1));
        user("u2", 60, "pro", day(1));
        user("u3", 70, "pro", day(1));

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gte("spend_7d", 30)), day(2), 2);

        assertEquals(List.of("u1", "u2"), result.entityIds());
        assertEquals(3, result.totalMatches());
        assertEquals(2, result.limit());
        assertTrue(result.truncated());
        assertEquals(1.0, result.matchedRate());
    }

    @Test
    void neAndOrderingOperators() {
        user("u1", 10, "free", day(1));
        user("u2", 20, "pro", day(1));
        user("u3", 30, "team", day(1));

        assertEquals(List.of("u2", "u3"), store.cohortSearch(
                List.of(CohortPredicate.ne("plan", "free")), day(2)).entityIds());
        assertEquals(List.of("u1"), store.cohortSearch(
                List.of(CohortPredicate.lt("spend_7d", 20)), day(2)).entityIds());
        assertEquals(List.of("u1", "u2"), store.cohortSearch(
                List.of(CohortPredicate.lte("spend_7d", 20)), day(2)).entityIds());
        assertEquals(List.of("u3"), store.cohortSearch(
                List.of(CohortPredicate.gt("spend_7d", 20)), day(2)).entityIds());
    }

    @Test
    void emptyStoreMatchesNobodyAndRatesAreZero() {
        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gte("spend_7d", 30)), day(2));

        assertEquals(0, result.knownEntities());
        assertEquals(0, result.totalMatches());
        assertEquals(0.0, result.matchedRate());
        assertEquals(0.0, result.matchedRateOfEvaluated());
    }

    @Test
    void valueOutsideDeclaredDomainMatchesNobodyNotAnError() {
        store.register(new FeatureDef("score", FeatureType.NUMERIC, 0, null,
                ValueConstraints.range(0.0, 100.0)));
        store.ingest("u1", "score", 50, day(1));

        CohortSearchResult result = store.cohortSearch(
                List.of(CohortPredicate.gt("score", 500)), day(2));

        assertEquals(0, result.totalMatches());
        assertEquals(1, result.evaluatedEntities());
    }

    @Test
    void badPredicatesAreRefused() {
        user("u1", 50, "pro", day(1));

        assertThrows(IllegalArgumentException.class, () ->
                store.cohortSearch(List.of(), day(2)));
        assertThrows(IllegalArgumentException.class, () ->
                store.cohortSearch(
                        List.of(CohortPredicate.eq("nope", 1)), day(2)));
        // Ordering a categorical feature invents an ordering.
        assertThrows(IllegalArgumentException.class, () ->
                store.cohortSearch(
                        List.of(CohortPredicate.gt("plan", "free")), day(2)));
        // Wrong value type for the feature.
        assertThrows(IllegalArgumentException.class, () ->
                store.cohortSearch(
                        List.of(CohortPredicate.eq("spend_7d", "lots")), day(2)));
        assertThrows(IllegalArgumentException.class, () ->
                store.cohortSearch(
                        List.of(CohortPredicate.eq("is_active", "yes")), day(2)));
        // Exact duplicate, once 30 and 30.0 normalize to one value.
        assertThrows(IllegalArgumentException.class, () ->
                store.cohortSearch(List.of(
                        CohortPredicate.gte("spend_7d", 30),
                        CohortPredicate.gte("spend_7d", 30.0)), day(2)));
        assertThrows(IllegalArgumentException.class, () ->
                store.cohortSearch(
                        List.of(CohortPredicate.gte("spend_7d", 30)), day(2), 0));
    }

    @Test
    void operatorParsingAcceptsNamesAndSymbols() {
        assertEquals(CohortOperator.GTE, CohortOperator.parse("gte"));
        assertEquals(CohortOperator.GTE, CohortOperator.parse(">="));
        assertEquals(CohortOperator.NE, CohortOperator.parse("!="));
        assertEquals(CohortOperator.EQ, CohortOperator.parse("EQ"));
        assertThrows(IllegalArgumentException.class,
                () -> CohortOperator.parse("contains"));
    }
}
