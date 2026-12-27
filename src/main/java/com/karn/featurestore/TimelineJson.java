package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;

/**
 * The one JSON shape for a {@link FeatureTimeline}, shared by the
 * CLI command and the HTTP route so the two surfaces cannot drift:
 * the entity and feature, the window asked for, the truncation
 * stated up front ({@code total_matching} beside {@code returned}),
 * the total stale-gap time, then the entries oldest first.
 *
 * <p>Absent facts render as JSON {@code null}, never omitted: an
 * unbounded window side, the newest entry's {@code next_event_time}
 * and a no-TTL entry's {@code fresh_through} are all explicit nulls,
 * so a consumer never has to distinguish "absent" from "field not
 * in this version". Durations render as seconds (a number),
 * instants as ISO-8601 strings, matching the rest of the API.
 */
final class TimelineJson {

    private TimelineJson() {
    }

    static String render(FeatureTimeline timeline) {
        return Json.object(
                Json.field("entity_id", Json.string(timeline.entityId())),
                Json.field("feature", Json.string(timeline.feature())),
                Json.field("derived", Boolean.toString(timeline.derived())),
                Json.field("deprecated",
                        Boolean.toString(timeline.deprecated())),
                Json.field("from", instant(timeline.from())),
                Json.field("to", instant(timeline.to())),
                Json.field("total_matching",
                        Json.value(timeline.totalMatching())),
                Json.field("returned", Json.value(timeline.entries().size())),
                Json.field("truncated",
                        Boolean.toString(timeline.truncated())),
                Json.field("total_stale_gap_seconds",
                        seconds(timeline.totalStaleGap())),
                Json.field("entries", Json.array(timeline.entries().stream()
                        .map(TimelineJson::renderEntry).toList())));
    }

    static String renderEntry(TimelineEntry entry) {
        return Json.object(
                Json.field("event_time", instant(entry.eventTime())),
                Json.field("value", Json.value(entry.value())),
                Json.field("next_event_time", instant(entry.nextEventTime())),
                Json.field("fresh_through", instant(entry.freshThrough())),
                Json.field("stale_gap_after_seconds",
                        seconds(entry.staleGapAfter())));
    }

    private static String instant(Instant instant) {
        return instant == null ? "null" : Json.string(instant.toString());
    }

    private static String seconds(Duration duration) {
        return Json.value(duration.toMillis() / 1000.0);
    }
}
