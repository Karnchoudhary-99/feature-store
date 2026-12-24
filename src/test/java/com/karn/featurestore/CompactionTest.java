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

class CompactionTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    private static Instant day(int n) {
        return T0.plus(Duration.ofDays(n));
    }

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        // user-42 plan: free (d0) -> pro (d10) -> team (d20)
        store.ingest("user-42", "plan", "free", day(0));
        store.ingest("user-42", "plan", "pro", day(10));
        store.ingest("user-42", "plan", "team", day(20));
        // user-42 txn: 1 (d0) -> 5 (d2) -> 12 (d4); spend mirrors it.
        store.ingest("user-42", "txn_count_7d", 1, day(0));
        store.ingest("user-42", "txn_count_7d", 5, day(2));
        store.ingest("user-42", "txn_count_7d", 12, day(4));
        store.ingest("user-42", "spend_7d", 10, day(0));
        store.ingest("user-42", "spend_7d", 50, day(2));
        store.ingest("user-42", "spend_7d", 120, day(4));
        // user-7: one old value only.
        store.ingest("user-7", "plan", "team", day(1));
    }

    @Test
    void readsAtOrAfterTheCutoffAreUnchanged() {
        Instant cutoff = day(3);
        // Capture the answers compaction must preserve.
        var planAtCutoff = store.asOf("user-42", "plan", cutoff);
        var txnAtCutoff = store.asOf("user-42", "txn_count_7d", cutoff);
        var derivedAtCutoff = store.asOf("user-42", "avg_txn_value", cutoff);
        var vectorLater = store.vector("user-42",
                List.of("plan", "txn_count_7d", "avg_txn_value"), day(5));

        CompactionResult result = store.compact(cutoff);

        // plan d0 is the sole pre-cutoff value (anchor, nothing older);
        // txn and spend each drop d0, keeping d2 as anchor.
        assertEquals(2, result.valuesRemoved());
        assertEquals(2, result.historiesCompacted());
        assertEquals(2, result.anchorsKept());
        assertEquals(1, result.entitiesAffected());
        assertEquals(8, result.valuesKept());
        assertEquals(planAtCutoff, store.asOf("user-42", "plan", cutoff));
        assertEquals(txnAtCutoff, store.asOf("user-42", "txn_count_7d", cutoff));
        assertEquals(derivedAtCutoff, store.asOf("user-42", "avg_txn_value", cutoff));
        assertEquals(vectorLater.values(), store.vector("user-42",
                List.of("plan", "txn_count_7d", "avg_txn_value"), day(5)).values());
        // The anchor keeps its original event time, not the cutoff.
        assertEquals(day(2),
                store.asOf("user-42", "txn_count_7d", cutoff).orElseThrow().eventTime());
    }

    @Test
    void ttlStalenessIsJudgedFromTheAnchorsRealEventTime() {
        // user-9's newest txn value predates the cutoff, so after
        // compaction the anchor is the value serving reads.
        store.ingest("user-9", "txn_count_7d", 1, day(0));
        store.ingest("user-9", "txn_count_7d", 5, day(2));
        store.compact(day(3));
        // Anchor txn=5 at d2, TTL 7d: fresh at d9 exactly, stale after —
        // exactly as before compaction. Re-stamping the anchor at the
        // cutoff would wrongly extend freshness to d10.
        assertEquals(5.0,
                store.asOf("user-9", "txn_count_7d", day(9)).orElseThrow().value());
        assertTrue(store.asOf("user-9", "txn_count_7d",
                day(9).plusSeconds(1)).isEmpty());
    }

    @Test
    void readsBeforeTheAnchorNoLongerReconstructThePast() {
        store.compact(day(3));
        // d1 used to read txn=1 (d0); that history is gone by design.
        assertTrue(store.asOf("user-42", "txn_count_7d", day(1)).isEmpty());
        // Between anchor and cutoff the answer is still exact.
        assertEquals(5.0,
                store.asOf("user-42", "txn_count_7d", day(2)).orElseThrow().value());
    }

    @Test
    void aValueExactlyAtTheCutoffIsKeptAndOlderOnesDrop() {
        CompactionResult result = store.compact(day(10));
        // plan: free(d0) is sole pre-cutoff anchor; pro(d10) at cutoff kept.
        assertEquals("free",
                store.asOf("user-42", "plan", day(10).minusSeconds(1))
                        .orElseThrow().value());
        assertEquals("pro",
                store.asOf("user-42", "plan", day(10)).orElseThrow().value());
        assertEquals("team", store.latest("user-42", "plan").orElseThrow().value());
        assertTrue(result.compactedAnything());
    }

    @Test
    void anEntityWithOnlyOldValuesKeepsItsNewestAndStaysKnown() {
        store.compact(day(30));
        assertTrue(store.entityIds().contains("user-7"));
        assertEquals("team", store.latest("user-7", "plan").orElseThrow().value());
        // user-42 plan collapses to team(d20) alone.
        assertEquals("team", store.latest("user-42", "plan").orElseThrow().value());
        assertTrue(store.asOf("user-42", "plan", day(15)).isEmpty());
    }

    @Test
    void compactionIsIdempotentAndMonotonic() {
        assertEquals(2, store.compact(day(3)).valuesRemoved());
        CompactionResult again = store.compact(day(3));
        assertEquals(0, again.valuesRemoved());
        assertFalse(again.compactedAnything());
        // An earlier cutoff cannot resurrect dropped history.
        assertEquals(0, store.compact(day(1)).valuesRemoved());
        assertTrue(store.asOf("user-42", "txn_count_7d", day(1)).isEmpty());
        // A later cutoff compacts further: plan free(d0) now drops
        // behind pro(d10) as anchor.
        CompactionResult later = store.compact(day(15));
        assertTrue(later.valuesRemoved() > 0);
        assertEquals("pro",
                store.asOf("user-42", "plan", day(15)).orElseThrow().value());
    }

    @Test
    void nothingBeforeTheCutoffMeansNothingRemoved() {
        CompactionResult result = store.compact(day(0));
        assertEquals(0, result.valuesRemoved());
        assertEquals(10, result.valuesKept());
        assertEquals(0, result.entitiesAffected());
    }

    @Test
    void scopedCompactionTouchesOnlyTheNamedFeature() {
        CompactionResult result = store.compact("txn_count_7d", day(3));
        assertEquals("txn_count_7d", result.featureName());
        assertEquals(1, result.valuesRemoved());
        // Counts cover the named feature only: anchor d2 + value d4.
        assertEquals(2, result.valuesKept());
        // spend_7d history is intact, plan history is intact.
        assertEquals(10.0,
                store.asOf("user-42", "spend_7d", day(1)).orElseThrow().value());
        assertTrue(store.asOf("user-42", "txn_count_7d", day(1)).isEmpty());
    }

    @Test
    void scopedCompactionValidatesTheFeatureName() {
        assertThrows(IllegalArgumentException.class,
                () -> store.compact("nope", day(3)));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.compact("avg_txn_value", day(3)));
        assertTrue(e.getMessage().contains("spend_7d"));
        assertThrows(NullPointerException.class,
                () -> store.compact("plan", null));
    }

    @Test
    void nullCutoffIsRejected() {
        assertThrows(NullPointerException.class, () -> store.compact(null));
    }
}
