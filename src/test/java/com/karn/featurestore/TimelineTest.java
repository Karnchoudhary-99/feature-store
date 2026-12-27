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

class TimelineTest {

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
    void listsObservedValuesOldestFirstWithServingSpans() {
        // Out-of-order ingestion lands at event time, so the
        // timeline is chronological regardless of arrival order.
        store.ingest("u1", "txn_count_7d", 9, day(10));
        store.ingest("u1", "txn_count_7d", 5, day(0));
        store.ingest("u1", "txn_count_7d", 7, day(3));

        FeatureTimeline timeline = store.timeline("u1", "txn_count_7d");
        assertEquals("u1", timeline.entityId());
        assertEquals("txn_count_7d", timeline.feature());
        assertFalse(timeline.derived());
        assertFalse(timeline.deprecated());
        assertNull(timeline.from());
        assertNull(timeline.to());
        assertEquals(3, timeline.totalMatching());
        assertFalse(timeline.truncated());
        assertEquals(List.of(5.0, 7.0, 9.0),
                timeline.entries().stream().map(TimelineEntry::value).toList());
        assertEquals(day(3), timeline.entries().get(0).nextEventTime());
        assertEquals(day(7), timeline.entries().get(0).freshThrough());
        assertEquals(day(10), timeline.entries().get(1).nextEventTime());
        assertNull(timeline.entries().get(2).nextEventTime());
        assertEquals(day(17), timeline.entries().get(2).freshThrough());
        assertEquals(5.0, timeline.first().orElseThrow().value());
        assertEquals(9.0, timeline.latest().orElseThrow().value());
    }

    @Test
    void servingAtAgreesWithAsOfAtEveryBoundary() {
        store.ingest("u1", "txn_count_7d", 5, day(0));
        store.ingest("u1", "txn_count_7d", 9, day(10));
        FeatureTimeline timeline = store.timeline("u1", "txn_count_7d");

        // Before the first event, at the event, exactly one TTL
        // old (still fresh), just past it (stale gap), and at the
        // next event (the newer value already serves).
        List<Instant> probes = List.of(
                day(-1), day(0), day(7), day(7).plusSeconds(1),
                day(9), day(10), day(17), day(17).plusSeconds(1));
        for (Instant probe : probes) {
            assertEquals(
                    store.asOf("u1", "txn_count_7d", probe)
                            .map(FeatureValue::value),
                    timeline.servingAt(probe).map(TimelineEntry::value),
                    "timeline and serving disagree at " + probe);
        }
        // The 3 days between ageing out (day 7) and the refresh
        // (day 10) are stale time, stated rather than hidden.
        assertEquals(Duration.ofDays(3),
                timeline.entries().get(0).staleGapAfter());
        assertEquals(Duration.ofDays(3), timeline.totalStaleGap());
    }

    @Test
    void refreshWhileFreshLeavesNoStaleGap() {
        store.ingest("u1", "txn_count_7d", 5, day(0));
        store.ingest("u1", "txn_count_7d", 5, day(3));
        FeatureTimeline timeline = store.timeline("u1", "txn_count_7d");
        // A same-value refresh is still an entry: it extends how
        // long the value stays fresh.
        assertEquals(2, timeline.entries().size());
        assertEquals(Duration.ZERO, timeline.totalStaleGap());
        assertEquals(day(10), timeline.latest().orElseThrow().freshThrough());
    }

    @Test
    void noTtlFeatureNeverGoesStale() {
        store.ingest("u1", "plan", "pro", day(2));
        TimelineEntry entry = store.timeline("u1", "plan").entries().get(0);
        assertNull(entry.freshThrough());
        assertTrue(entry.freshUntil().isEmpty());
        assertTrue(entry.servesAt(day(3650)));
        assertEquals(Duration.ZERO, entry.staleGapAfter());
    }

    @Test
    void windowSelectsByEventTimeHalfOpen() {
        store.ingest("u1", "txn_count_7d", 1, day(0));
        store.ingest("u1", "txn_count_7d", 2, day(5));
        store.ingest("u1", "txn_count_7d", 3, day(10));

        FeatureTimeline window = store.timeline(
                "u1", "txn_count_7d", day(5), day(10), 0);
        // [from, to): the day-5 entry is in, the day-10 entry is
        // not, and the day-0 entry is not repeated even though it
        // was still serving at day 5.
        assertEquals(List.of(2.0),
                window.entries().stream().map(TimelineEntry::value).toList());
        assertEquals(1, window.totalMatching());
        assertEquals(day(5), window.from());
        assertEquals(day(10), window.to());

        FeatureTimeline unboundedEnd = store.timeline(
                "u1", "txn_count_7d", day(5), null, 0);
        assertEquals(2, unboundedEnd.entries().size());
        FeatureTimeline unboundedStart = store.timeline(
                "u1", "txn_count_7d", null, day(5), 0);
        assertEquals(List.of(1.0),
                unboundedStart.entries().stream()
                        .map(TimelineEntry::value).toList());
    }

    @Test
    void limitKeepsNewestAndStatesTruncation() {
        for (int i = 0; i < 5; i++) {
            store.ingest("u1", "txn_count_7d", i, day(i));
        }
        FeatureTimeline limited = store.timeline(
                "u1", "txn_count_7d", null, null, 2);
        assertEquals(List.of(3.0, 4.0),
                limited.entries().stream().map(TimelineEntry::value).toList());
        assertEquals(5, limited.totalMatching());
        assertTrue(limited.truncated());

        FeatureTimeline exact = store.timeline(
                "u1", "txn_count_7d", null, null, 5);
        assertEquals(5, exact.entries().size());
        assertFalse(exact.truncated());
    }

    @Test
    void unknownEntityIsEmptyUnknownFeatureThrows() {
        FeatureTimeline ghost = store.timeline("ghost", "txn_count_7d");
        assertTrue(ghost.entries().isEmpty());
        assertEquals(0, ghost.totalMatching());
        assertTrue(ghost.first().isEmpty());
        assertTrue(ghost.latest().isEmpty());
        assertEquals(Duration.ZERO, ghost.totalStaleGap());

        // A typo must not read as "no data".
        assertThrows(IllegalArgumentException.class,
                () -> store.timeline("u1", "txn_count"));
        assertThrows(IllegalArgumentException.class,
                () -> store.timeline(" ", "plan"));
        assertThrows(IllegalArgumentException.class,
                () -> store.timeline("u1", "plan", day(2), day(2), 0));
        assertThrows(IllegalArgumentException.class,
                () -> store.timeline("u1", "plan", day(3), day(2), 0));
        assertThrows(IllegalArgumentException.class,
                () -> store.timeline("u1", "plan", null, null, -1));
    }

    @Test
    void sameInstantReplacementIsOneEntry() {
        store.ingest("u1", "plan", "pro", day(1));
        store.ingest("u1", "plan", "team", day(1));
        FeatureTimeline timeline = store.timeline("u1", "plan");
        assertEquals(1, timeline.entries().size());
        assertEquals("team", timeline.entries().get(0).value());
    }

    @Test
    void deprecatedFeatureHistoryStillReads() {
        store.ingest("u1", "plan", "pro", day(1));
        store.deprecate("plan", "replaced by tier", null, day(2));
        FeatureTimeline timeline = store.timeline("u1", "plan");
        assertTrue(timeline.deprecated());
        assertEquals(List.of("pro"),
                timeline.entries().stream().map(TimelineEntry::value).toList());
    }

    @Test
    void recordValidationRejectsImpossibleSpans() {
        assertThrows(IllegalArgumentException.class, () -> new TimelineEntry(
                day(1), 5.0, day(1), null));
        assertThrows(IllegalArgumentException.class, () -> new TimelineEntry(
                day(1), 5.0, null, day(0)));
        TimelineEntry one = new TimelineEntry(day(1), 5.0, day(2), null);
        TimelineEntry sameTime = new TimelineEntry(day(1), 6.0, null, null);
        assertThrows(IllegalArgumentException.class, () -> new FeatureTimeline(
                "u1", "plan", false, false, null, null, 2,
                List.of(one, sameTime)));
        assertThrows(IllegalArgumentException.class, () -> new FeatureTimeline(
                "u1", "plan", false, false, null, null, 0, List.of(one)));
        assertThrows(IllegalArgumentException.class, () -> new FeatureTimeline(
                "u1", "plan", false, false, day(2), null, 1, List.of(one)));
    }
}
