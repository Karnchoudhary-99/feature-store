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

class VectorDiffTest {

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
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
    }

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    @Test
    void classifiesEveryKindInServingOrder() {
        store.ingest("u1", "txn_count_7d", 12, day(2));
        store.ingest("u1", "plan", "free", day(0));
        store.ingest("u1", "plan", "pro", day(10));
        store.ingest("u1", "spend_7d", 120, day(15));
        // is_active never ingested.
        VectorDiff diff = store.diff("u1",
                List.of("txn_count_7d", "plan", "spend_7d", "is_active"),
                day(5), day(20));

        assertEquals("u1", diff.entityId());
        assertEquals("", diff.viewId());
        assertEquals(day(5), diff.from());
        assertEquals(day(20), diff.to());
        assertEquals(List.of("txn_count_7d", "plan", "spend_7d", "is_active"),
                diff.names());
        // Aged out Dec 9 with nothing ingested since: the change a
        // value-only comparison would call 12 -> 0 without saying
        // the 0 is a substitute.
        FeatureChange txn = diff.change("txn_count_7d").orElseThrow();
        assertEquals(ChangeKind.BECAME_DEFAULTED, txn.kind());
        assertEquals(12.0, txn.beforeValue());
        assertEquals(0.0, txn.afterValue());
        assertEquals(ExplanationStatus.FRESH, txn.beforeStatus());
        assertEquals(ExplanationStatus.STALE, txn.afterStatus());
        assertEquals(day(2), txn.beforeEventTime());
        assertEquals(day(2), txn.afterEventTime());
        assertTrue(txn.servedValueChanged());
        assertTrue(txn.statusChanged());
        assertNull(txn.numericDelta());
        // A real upgrade, observed at both ends.
        FeatureChange plan = diff.change("plan").orElseThrow();
        assertEquals(ChangeKind.VALUE_CHANGED, plan.kind());
        assertEquals("free", plan.beforeValue());
        assertEquals("pro", plan.afterValue());
        assertNull(plan.numericDelta());
        // Missing then, fresh now.
        FeatureChange spend = diff.change("spend_7d").orElseThrow();
        assertEquals(ChangeKind.BECAME_OBSERVED, spend.kind());
        assertEquals(ExplanationStatus.MISSING, spend.beforeStatus());
        assertNull(spend.beforeEventTime());
        assertEquals(120.0, spend.afterValue());
        assertEquals(day(15), spend.afterEventTime());
        // Never there at either end.
        FeatureChange active = diff.change("is_active").orElseThrow();
        assertEquals(ChangeKind.STILL_DEFAULTED, active.kind());
        assertEquals(false, active.beforeValue());
        assertEquals(false, active.afterValue());
        assertFalse(active.servedValueChanged());
        assertFalse(active.statusChanged());

        // is_active was the same substitute at both ends: not a
        // change a model would notice.
        assertEquals(3, diff.changedCount());
        assertFalse(diff.unchanged());
        assertTrue(diff.anyBecameDefaulted());
        assertEquals(List.of("txn_count_7d"),
                diff.namesOfKind(ChangeKind.BECAME_DEFAULTED));
        assertTrue(diff.summary().contains("3/4 changed"), diff.summary());
        assertTrue(diff.summary().contains("became defaulted [txn_count_7d]"),
                diff.summary());
    }

    @Test
    void numericDeltaOnlyBetweenObservedValues() {
        store.ingest("u1", "txn_count_7d", 12, day(0));
        store.ingest("u1", "txn_count_7d", 5, day(3));
        store.ingest("u1", "spend_7d", 100, day(0));
        store.ingest("u1", "spend_7d", 130, day(3));
        VectorDiff diff = store.diff("u1",
                List.of("txn_count_7d", "spend_7d"), day(1), day(4));
        assertEquals(-7.0, diff.change("txn_count_7d").orElseThrow().numericDelta());
        assertEquals(30.0, diff.change("spend_7d").orElseThrow().numericDelta());
        assertTrue(diff.change("spend_7d").orElseThrow().summary()
                .contains("delta +30"));
        assertTrue(diff.change("txn_count_7d").orElseThrow().summary()
                .contains("delta -7"));
    }

    @Test
    void sameValueRefreshIsUnchangedButRefreshed() {
        store.ingest("u1", "txn_count_7d", 12, day(0));
        store.ingest("u1", "txn_count_7d", 12, day(5));
        store.ingest("u1", "plan", "pro", day(0));
        VectorDiff diff = store.diff("u1",
                List.of("txn_count_7d", "plan"), day(1), day(6));
        FeatureChange txn = diff.change("txn_count_7d").orElseThrow();
        assertEquals(ChangeKind.UNCHANGED, txn.kind());
        assertTrue(txn.refreshed());
        assertEquals(0.0, txn.numericDelta());
        assertFalse(diff.change("plan").orElseThrow().refreshed());
        assertTrue(diff.unchanged());
        assertEquals(0, diff.changedCount());
        assertFalse(diff.anyBecameDefaulted());
    }

    @Test
    void defaultEqualToObservedStillBecameDefaulted() {
        // The model sees 0 at both ends; only the status says the
        // second 0 is a substitute. That must not read as unchanged.
        store.ingest("u1", "txn_count_7d", 0, day(0));
        VectorDiff diff = store.diff("u1", List.of("txn_count_7d"),
                day(1), day(20));
        FeatureChange txn = diff.changes().get(0);
        assertEquals(ChangeKind.BECAME_DEFAULTED, txn.kind());
        assertFalse(txn.servedValueChanged());
        assertTrue(txn.statusChanged());
        assertEquals(1, diff.changedCount());
    }

    @Test
    void stillDefaultedCanChangeReason() {
        // A late value lands already aged out: missing becomes
        // stale, defaulted throughout, and the statuses say so.
        store.ingest("u1", "txn_count_7d", 9, day(0));
        VectorDiff diff = store.diff("u1", List.of("txn_count_7d"),
                day(-1), day(20));
        FeatureChange txn = diff.changes().get(0);
        assertEquals(ChangeKind.STILL_DEFAULTED, txn.kind());
        assertEquals(ExplanationStatus.MISSING, txn.beforeStatus());
        assertEquals(ExplanationStatus.STALE, txn.afterStatus());
        assertTrue(txn.statusChanged());
        assertEquals(day(0), txn.afterEventTime());
    }

    @Test
    void exactlyOneTtlOldIsStillFreshAtBothEnds() {
        store.ingest("u1", "txn_count_7d", 12, day(0));
        VectorDiff diff = store.diff("u1", List.of("txn_count_7d"),
                day(0), day(7));
        assertEquals(ChangeKind.UNCHANGED, diff.changes().get(0).kind());
        VectorDiff past = store.diff("u1", List.of("txn_count_7d"),
                day(7), day(7).plusSeconds(1));
        assertEquals(ChangeKind.BECAME_DEFAULTED, past.changes().get(0).kind());
    }

    @Test
    void agreesWithServedVectorsAndExplanations() {
        store.ingest("u1", "txn_count_7d", 12, day(2));
        store.ingest("u1", "plan", "pro", day(10));
        List<String> names = List.of("txn_count_7d", "plan", "is_active");
        VectorDiff diff = store.diff("u1", names, day(5), day(20));
        FeatureVector before = store.vectorAsOf("u1", names, day(5));
        FeatureVector after = store.vectorAsOf("u1", names, day(20));
        for (FeatureChange change : diff.changes()) {
            assertEquals(before.get(change.feature()), change.beforeValue());
            assertEquals(after.get(change.feature()), change.afterValue());
            assertEquals(before.wasDefaulted(change.feature()),
                    change.beforeStatus().defaulted());
            assertEquals(after.wasDefaulted(change.feature()),
                    change.afterStatus().defaulted());
        }
    }

    @Test
    void futureValuesInvisibleToBothSides() {
        store.ingest("u1", "plan", "pro", day(30));
        VectorDiff diff = store.diff("u1", List.of("plan"), day(5), day(20));
        assertEquals(ChangeKind.STILL_DEFAULTED, diff.changes().get(0).kind());
        assertEquals("free", diff.changes().get(0).afterValue());
    }

    @Test
    void equalInstantsReportUnchangedReversedRefused() {
        store.ingest("u1", "plan", "pro", day(0));
        VectorDiff same = store.diff("u1", List.of("plan", "is_active"),
                day(5), day(5));
        assertEquals(ChangeKind.UNCHANGED,
                same.change("plan").orElseThrow().kind());
        assertEquals(ChangeKind.STILL_DEFAULTED,
                same.change("is_active").orElseThrow().kind());
        IllegalArgumentException reversed = assertThrows(
                IllegalArgumentException.class,
                () -> store.diff("u1", List.of("plan"), day(5), day(1)));
        assertTrue(reversed.getMessage().contains("from <= to"),
                reversed.getMessage());
    }

    @Test
    void unknownEntityStillDefaultedUnknownFeatureRefused() {
        VectorDiff ghost = store.diff("ghost",
                List.of("txn_count_7d", "plan"), day(1), day(2));
        assertEquals(2, ghost.ofKind(ChangeKind.STILL_DEFAULTED).size());
        assertThrows(IllegalArgumentException.class,
                () -> store.diff("u1", List.of("txn_count"), day(1), day(2)));
        assertThrows(IllegalArgumentException.class,
                () -> store.diff("u1", List.of("plan", "plan"), day(1), day(2)));
        assertThrows(IllegalArgumentException.class,
                () -> store.diff("u1", List.of(), day(1), day(2)));
        assertThrows(IllegalArgumentException.class,
                () -> store.diff(" ", List.of("plan"), day(1), day(2)));
    }

    @Test
    void pinnedViewDiffNamesTheView() {
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "is_active")));
        store.registerView(new FeatureView("churn", 2,
                List.of("plan", "is_active", "txn_count_7d")));
        store.ingest("u1", "plan", "free", day(0));
        store.ingest("u1", "plan", "pro", day(10));
        VectorDiff diff = store.diff("u1", "churn", 1, day(5), day(20));
        assertEquals("churn@v1", diff.viewId());
        assertEquals(List.of("plan", "is_active"), diff.names());
        assertEquals(ChangeKind.VALUE_CHANGED,
                diff.change("plan").orElseThrow().kind());
        VectorDiff byObject = store.diff("u1",
                store.view("churn", 2).orElseThrow(), day(5), day(20));
        assertEquals("churn@v2", byObject.viewId());
        assertEquals(3, byObject.changes().size());
        assertThrows(IllegalArgumentException.class,
                () -> store.diff("u1", "churn", 9, day(5), day(20)));
    }

    @Test
    void recordValidationRejectsImpossibleChanges() {
        // Kind that contradicts the statuses.
        assertThrows(IllegalArgumentException.class, () -> new FeatureChange(
                "plan", ChangeKind.UNCHANGED, "free", "pro",
                ExplanationStatus.FRESH, ExplanationStatus.FRESH,
                day(0), day(1), false, false, null));
        // A delta against a default.
        assertThrows(IllegalArgumentException.class, () -> new FeatureChange(
                "txn_count_7d", ChangeKind.BECAME_DEFAULTED, 12.0, 0.0,
                ExplanationStatus.FRESH, ExplanationStatus.STALE,
                day(0), day(0), false, false, -12.0));
        // A wrong delta.
        assertThrows(IllegalArgumentException.class, () -> new FeatureChange(
                "txn_count_7d", ChangeKind.VALUE_CHANGED, 12.0, 5.0,
                ExplanationStatus.FRESH, ExplanationStatus.FRESH,
                day(0), day(1), false, false, -6.0));
        // Fresh without an event.
        assertThrows(IllegalArgumentException.class, () -> new FeatureChange(
                "plan", ChangeKind.VALUE_CHANGED, "free", "pro",
                ExplanationStatus.FRESH, ExplanationStatus.FRESH,
                null, day(1), false, false, null));
        // Reversed instants and duplicate entries on the diff.
        FeatureChange ok = new FeatureChange(
                "plan", ChangeKind.UNCHANGED, "pro", "pro",
                ExplanationStatus.FRESH, ExplanationStatus.FRESH,
                day(0), day(0), false, false, null);
        assertThrows(IllegalArgumentException.class,
                () -> new VectorDiff("u1", "", day(2), day(1), List.of(ok)));
        assertThrows(IllegalArgumentException.class,
                () -> new VectorDiff("u1", "", day(1), day(2), List.of(ok, ok)));
        assertThrows(IllegalArgumentException.class,
                () -> new VectorDiff("u1", "", day(1), day(2), List.of()));
    }
}
