package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimelineJsonTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void rendersWindowTruncationAndEntries() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.ingest("u1", "txn_count_7d", 5, T0);
        store.ingest("u1", "txn_count_7d", 9, T0.plus(Duration.ofDays(10)));

        String json = TimelineJson.render(store.timeline(
                "u1", "txn_count_7d", null, null, 1));
        assertTrue(json.contains("\"entity_id\":\"u1\""), json);
        assertTrue(json.contains("\"feature\":\"txn_count_7d\""), json);
        assertTrue(json.contains("\"derived\":false"), json);
        assertTrue(json.contains("\"deprecated\":false"), json);
        assertTrue(json.contains("\"from\":null"), json);
        assertTrue(json.contains("\"to\":null"), json);
        assertTrue(json.contains("\"total_matching\":2"), json);
        assertTrue(json.contains("\"returned\":1"), json);
        assertTrue(json.contains("\"truncated\":true"), json);
        // Only the kept entry's gap counts: the newest has none.
        assertTrue(json.contains("\"total_stale_gap_seconds\":0"), json);
        assertTrue(json.contains("\"value\":9"), json);
        assertTrue(json.contains("\"next_event_time\":null"), json);
        assertTrue(json.contains(
                "\"fresh_through\":\"2026-12-18T00:00:00Z\""), json);
    }

    @Test
    void rendersStaleGapAndCategoricalValues() {
        FeatureTimeline timeline = new FeatureTimeline(
                "u1", "plan", false, true,
                T0, T0.plus(Duration.ofDays(30)), 2,
                List.of(
                        new TimelineEntry(T0, "pro",
                                T0.plus(Duration.ofDays(10)),
                                T0.plus(Duration.ofDays(7))),
                        new TimelineEntry(T0.plus(Duration.ofDays(10)), "team",
                                null, null)));
        String json = TimelineJson.render(timeline);
        assertTrue(json.contains("\"deprecated\":true"), json);
        assertTrue(json.contains("\"from\":\"2026-12-01T00:00:00Z\""), json);
        assertTrue(json.contains("\"to\":\"2026-12-31T00:00:00Z\""), json);
        assertTrue(json.contains("\"truncated\":false"), json);
        assertTrue(json.contains("\"total_stale_gap_seconds\":259200"), json);
        assertTrue(json.contains("\"value\":\"pro\""), json);
        assertTrue(json.contains("\"stale_gap_after_seconds\":259200"), json);
        assertTrue(json.contains("\"value\":\"team\""), json);
        assertTrue(json.contains("\"fresh_through\":null"), json);
        assertEquals(json, TimelineJson.render(timeline));
    }

    @Test
    void emptyTimelineRendersEmptyEntries() {
        String json = TimelineJson.render(new FeatureTimeline(
                "ghost", "plan", false, false, null, null, 0, List.of()));
        assertTrue(json.contains("\"total_matching\":0"), json);
        assertTrue(json.contains("\"returned\":0"), json);
        assertTrue(json.contains("\"entries\":[]"), json);
    }
}
