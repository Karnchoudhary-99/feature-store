package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CorrelationTest {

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
    }

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    private void pair(String entity, double txn, double spend, Instant at) {
        store.ingest(entity, "txn_count_7d", txn, at);
        store.ingest(entity, "spend_7d", spend, at);
    }

    @Test
    void perfectLinearPairCorrelatesAtOne() {
        pair("u1", 1, 10, day(1));
        pair("u2", 2, 20, day(1));
        pair("u3", 3, 30, day(1));
        pair("u4", 4, 40, day(1));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        assertEquals(FeatureCorrelation.Status.OK, result.status());
        assertTrue(result.sufficient());
        assertEquals(1.0, result.pearson(), 1e-12);
        assertEquals(1.0, result.spearman(), 1e-12);
        assertEquals(4, result.knownEntities());
        assertEquals(4, result.pairedEntities());
        assertEquals(0, result.onlyA());
        assertEquals(0, result.onlyB());
        assertEquals(0, result.neither());
        assertEquals(1.0, result.pairedRate());
        assertEquals("very_strong", result.strength());
        assertEquals("positive", result.direction());
        assertTrue(result.redundant(0.9));
        assertFalse(result.derivedA());
        assertFalse(result.derivedB());
    }

    @Test
    void perfectNegativePairCorrelatesAtMinusOne() {
        pair("u1", 1, 40, day(1));
        pair("u2", 2, 30, day(1));
        pair("u3", 3, 20, day(1));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        assertEquals(-1.0, result.pearson(), 1e-12);
        assertEquals(-1.0, result.spearman(), 1e-12);
        assertEquals("negative", result.direction());
        assertEquals(1.0, result.absPearson(), 1e-12);
        // Redundancy is about magnitude: a perfect negative pair
        // carries the same duplicated signal.
        assertTrue(result.redundant(0.9));
    }

    @Test
    void pearsonMatchesHandComputedValue() {
        pair("u1", 1, 1, day(1));
        pair("u2", 2, 2, day(1));
        pair("u3", 3, 4, day(1));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        // cov 3, varX 2, varY 14/3 -> 3 / sqrt(28/3).
        assertEquals(3.0 / Math.sqrt(28.0 / 3.0), result.pearson(), 1e-12);
        assertEquals(1.0, result.spearman(), 1e-12);
    }

    @Test
    void spearmanSeesMonotoneShapePearsonDiscounts() {
        pair("u1", 1, 1, day(1));
        pair("u2", 2, 4, day(1));
        pair("u3", 3, 9, day(1));
        pair("u4", 4, 16, day(1));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        assertEquals(1.0, result.spearman(), 1e-12);
        assertTrue(result.pearson() > 0.98 && result.pearson() < 1.0,
                "pearson " + result.pearson());
    }

    @Test
    void spearmanTiesShareAverageRanks() {
        pair("u1", 1, 10, day(1));
        pair("u2", 1, 20, day(1));
        pair("u3", 2, 30, day(1));
        pair("u4", 3, 40, day(1));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        // Ranks x: 1.5, 1.5, 3, 4 against y: 1, 2, 3, 4
        // -> 4.5 / sqrt(4.5 * 5).
        assertEquals(4.5 / Math.sqrt(22.5), result.spearman(), 1e-12);
    }

    @Test
    void fewerThanThreePairedIsInsufficientNeverPlusMinusOne() {
        pair("u1", 1, 10, day(1));
        pair("u2", 2, 20, day(1));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        assertEquals(FeatureCorrelation.Status.INSUFFICIENT_DATA,
                result.status());
        assertFalse(result.sufficient());
        assertNull(result.pearson());
        assertNull(result.spearman());
        assertNull(result.strength());
        assertNull(result.direction());
        assertNull(result.absPearson());
        assertFalse(result.redundant(0.5));
        assertEquals(2, result.pairedEntities());
    }

    @Test
    void constantSeriesIsUndefinedNotZero() {
        pair("u1", 5, 10, day(1));
        pair("u2", 5, 20, day(1));
        pair("u3", 5, 30, day(1));
        pair("u4", 5, 40, day(1));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        assertEquals(FeatureCorrelation.Status.CONSTANT, result.status());
        assertNull(result.pearson());
        assertNull(result.spearman());
        assertEquals(4, result.pairedEntities());
        assertFalse(result.redundant(0.1));
    }

    @Test
    void staleMissingAndFutureNeverEnterTheCoefficient() {
        pair("u1", 1, 10, day(1));
        pair("u2", 2, 20, day(1));
        pair("u3", 3, 30, day(1));
        // u4 would break the line, but its values are stale at day 20
        // (ingested day 1, TTL 7 days): serving defaults it, so it
        // must not move the coefficient.
        pair("u4", 100, 1, day(1));
        // u5 has only one side; u6 is known (plan) but has neither;
        // u7's pair is in the future relative to the judgement.
        store.ingest("u5", "txn_count_7d", 9, day(19));
        store.ingest("u6", "plan", "pro", day(19));
        pair("u7", 50, 1, day(25));
        // Fresh cohort at day 20.
        pair("u1", 1, 10, day(19));
        pair("u2", 2, 20, day(19));
        pair("u3", 3, 30, day(19));

        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(20));

        assertEquals(1.0, result.pearson(), 1e-12);
        assertEquals(7, result.knownEntities());
        assertEquals(3, result.pairedEntities());
        assertEquals(1, result.onlyA());
        assertEquals(0, result.onlyB());
        assertEquals(3, result.neither());
    }

    @Test
    void exactlyOneTtlOldStillCountsAsFresh() {
        pair("u1", 1, 10, day(1));
        pair("u2", 2, 20, day(1));
        pair("u3", 3, 30, day(1));

        // Day 8 is exactly one 7-day TTL after day 1: still fresh,
        // the same boundary serving uses.
        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(8));
        assertEquals(3, result.pairedEntities());
        assertEquals(1.0, result.pearson(), 1e-12);

        FeatureCorrelation aged =
                store.correlation("txn_count_7d", "spend_7d",
                        day(8).plusSeconds(1));
        assertEquals(0, aged.pairedEntities());
        assertEquals(FeatureCorrelation.Status.INSUFFICIENT_DATA,
                aged.status());
    }

    @Test
    void nonNumericUnknownAndSelfAreRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> store.correlation("txn_count_7d", "plan", day(2)));
        assertThrows(IllegalArgumentException.class,
                () -> store.correlation("plan", "spend_7d", day(2)));
        assertThrows(IllegalArgumentException.class,
                () -> store.correlation("txn_count_7d", "nope", day(2)));
        assertThrows(IllegalArgumentException.class,
                () -> store.correlation("spend_7d", "spend_7d", day(2)));
    }

    @Test
    void redundantThresholdIsValidated() {
        pair("u1", 1, 10, day(1));
        pair("u2", 2, 20, day(1));
        pair("u3", 3, 30, day(1));
        FeatureCorrelation result =
                store.correlation("txn_count_7d", "spend_7d", day(2));

        assertThrows(IllegalArgumentException.class,
                () -> result.redundant(0));
        assertThrows(IllegalArgumentException.class,
                () -> result.redundant(1.5));
        assertThrows(IllegalArgumentException.class,
                () -> result.redundant(Double.NaN));
        assertTrue(result.redundant(1.0));
    }

    @Test
    void recordRejectsContradictions() {
        // Counts that do not sum to the population.
        assertThrows(IllegalArgumentException.class, () ->
                new FeatureCorrelation("a", "b", false, false, day(1),
                        10, 3, 0, 0, 0,
                        FeatureCorrelation.Status.OK, 0.5, 0.5));
        // An ok coefficient from two points.
        assertThrows(IllegalArgumentException.class, () ->
                new FeatureCorrelation("a", "b", false, false, day(1),
                        2, 2, 0, 0, 0,
                        FeatureCorrelation.Status.OK, 1.0, 1.0));
        // Invented coefficients on an undefined pair.
        assertThrows(IllegalArgumentException.class, () ->
                new FeatureCorrelation("a", "b", false, false, day(1),
                        2, 2, 0, 0, 0,
                        FeatureCorrelation.Status.INSUFFICIENT_DATA, 0.0, 0.0));
        // Out-of-range coefficient.
        assertThrows(IllegalArgumentException.class, () ->
                new FeatureCorrelation("a", "b", false, false, day(1),
                        3, 3, 0, 0, 0,
                        FeatureCorrelation.Status.OK, 1.2, 0.5));
        // Self-pair.
        assertThrows(IllegalArgumentException.class, () ->
                new FeatureCorrelation("a", "a", false, false, day(1),
                        3, 3, 0, 0, 0,
                        FeatureCorrelation.Status.OK, 1.0, 1.0));
    }
}
