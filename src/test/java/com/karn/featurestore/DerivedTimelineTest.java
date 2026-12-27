package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DerivedTimelineTest {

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

    @Test
    void entriesStartWhenEveryInputIsFresh() {
        store.ingest("u1", "spend_7d", 100, day(0));
        // No avg entry at day 0: txn_count_7d is missing, so
        // serving substituted the default — never an entry.
        store.ingest("u1", "txn_count_7d", 4, day(2));
        store.ingest("u1", "spend_7d", 120, day(3));

        FeatureTimeline timeline = store.timeline("u1", "avg_txn_value");
        assertTrue(timeline.derived());
        assertEquals(List.of(25.0, 30.0),
                timeline.entries().stream().map(TimelineEntry::value).toList());
        assertEquals(day(2), timeline.entries().get(0).eventTime());
        assertEquals(day(3), timeline.entries().get(0).nextEventTime());
        // Limiting input is spend_7d from day 0 for the first
        // entry, txn_count_7d from day 2 for the second.
        assertEquals(day(7), timeline.entries().get(0).freshThrough());
        assertEquals(day(9), timeline.entries().get(1).freshThrough());
        assertNull(timeline.entries().get(1).nextEventTime());
    }

    @Test
    void servingAtAgreesWithAsOfAcrossStaleGap() {
        store.ingest("u1", "spend_7d", 100, day(0));
        store.ingest("u1", "txn_count_7d", 4, day(0));
        // Refreshing only spend at day 10 cannot revive the
        // derived value: txn_count_7d aged out at day 7.
        store.ingest("u1", "spend_7d", 200, day(10));
        store.ingest("u1", "txn_count_7d", 5, day(12));

        FeatureTimeline timeline = store.timeline("u1", "avg_txn_value");
        assertEquals(List.of(25.0, 40.0),
                timeline.entries().stream().map(TimelineEntry::value).toList());
        assertEquals(day(10), timeline.entries().get(0).nextEventTime());
        assertEquals(Duration.ofDays(3),
                timeline.entries().get(0).staleGapAfter());

        List<Instant> probes = List.of(
                day(-1), day(0), day(7), day(7).plusSeconds(1),
                day(10), day(11), day(12), day(17), day(17).plusSeconds(1));
        for (Instant probe : probes) {
            assertEquals(
                    store.asOf("u1", "avg_txn_value", probe)
                            .map(FeatureValue::value),
                    timeline.servingAt(probe).map(TimelineEntry::value),
                    "timeline and serving disagree at " + probe);
        }
    }

    @Test
    void sameValueRecomputationIsKeptAsRefresh() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_spender", FeatureType.BOOLEAN, false),
                List.of("spend_7d"),
                Transformations.isAtLeast("spend_7d", 50)));
        store.ingest("u1", "spend_7d", 100, day(0));
        store.ingest("u1", "spend_7d", 150, day(5));

        FeatureTimeline timeline = store.timeline("u1", "is_high_spender");
        assertEquals(List.of(true, true),
                timeline.entries().stream().map(TimelineEntry::value).toList());
        assertEquals(day(12), timeline.latest().orElseThrow().freshThrough());
    }

    @Test
    void transformationFailureEndsPreviousEntryWithoutNewEntry() {
        store.register(new FeatureDef("divisor", FeatureType.NUMERIC, 1));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("spend_per_unit", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "divisor"),
                inputs -> {
                    double divisor = (Double) inputs.get("divisor");
                    if (divisor == 0) {
                        throw new IllegalArgumentException("divisor is zero");
                    }
                    return (Double) inputs.get("spend_7d") / divisor;
                }));
        store.ingest("u1", "spend_7d", 100, day(0));
        store.ingest("u1", "divisor", 4, day(0));
        store.ingest("u1", "divisor", 0, day(3));
        store.ingest("u1", "divisor", 2, day(5));

        FeatureTimeline timeline = store.timeline("u1", "spend_per_unit");
        assertEquals(List.of(25.0, 50.0),
                timeline.entries().stream().map(TimelineEntry::value).toList());
        // The day-3 failure supersedes the day-0 entry even
        // though it produced no entry of its own: serving at
        // day 4 substituted the default, and the timeline says so.
        assertEquals(day(3), timeline.entries().get(0).nextEventTime());
        assertTrue(timeline.servingAt(day(4)).isEmpty());
        assertTrue(store.asOf("u1", "spend_per_unit", day(4)).isEmpty());
        // No TTL on divisor and spend is fresh through day 7, so
        // the second entry inherits day 7.
        assertEquals(day(7), timeline.entries().get(1).freshThrough());
    }

    @Test
    void nestedDerivedUsesTransitiveRawChangePoints() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value_x2", FeatureType.NUMERIC, 0),
                List.of("avg_txn_value"),
                inputs -> (Double) inputs.get("avg_txn_value") * 2));
        store.ingest("u1", "spend_7d", 100, day(0));
        store.ingest("u1", "txn_count_7d", 4, day(1));
        store.ingest("u1", "txn_count_7d", 2, day(2));

        FeatureTimeline timeline = store.timeline("u1", "avg_txn_value_x2");
        assertEquals(List.of(50.0, 100.0),
                timeline.entries().stream().map(TimelineEntry::value).toList());
        assertEquals(day(1), timeline.entries().get(0).eventTime());
        assertEquals(day(7), timeline.entries().get(0).freshThrough());
    }

    @Test
    void unknownEntityDerivedTimelineIsEmpty() {
        FeatureTimeline timeline = store.timeline("ghost", "avg_txn_value");
        assertTrue(timeline.derived());
        assertTrue(timeline.entries().isEmpty());
        assertEquals(0, timeline.totalMatching());
    }
}
