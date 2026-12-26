package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;

/**
 * The one JSON shape for an {@link AvailabilityReport}, shared by
 * the CLI command and the HTTP routes so the two surfaces cannot
 * drift: the window, the pinned view (or null for an ad-hoc list),
 * the roll-up first — mean availability, total gaps and the worst
 * gap, before any per-feature detail — then one row per feature
 * with its entity-time partition and its entities worst first.
 *
 * <p>Durations render as seconds (a number), instants as ISO-8601
 * strings, matching the rest of the API. Nothing is omitted: a
 * feature with no gaps still renders {@code "longest_gap_seconds":0}
 * so a consumer never distinguishes "absent" from "not in this
 * version".
 */
final class AvailabilityJson {

    private AvailabilityJson() {
    }

    static String render(AvailabilityReport report) {
        return Json.object(
                Json.field("from", Json.string(report.from().toString())),
                Json.field("to", Json.string(report.to().toString())),
                Json.field("window_seconds", seconds(report.window())),
                Json.field("view", report.viewId().isEmpty()
                        ? "null" : Json.string(report.viewId())),
                Json.field("entities", Json.value(report.entities())),
                Json.field("mean_availability_rate",
                        Json.value(report.meanAvailabilityRate())),
                Json.field("fully_available",
                        Json.value(report.fullyAvailable())),
                Json.field("total_gaps", Json.value(report.totalGaps())),
                Json.field("longest_gap_seconds",
                        seconds(report.longestGap())),
                Json.field("gapped", Json.stringArray(report.gappedFeatures()
                        .stream().map(FeatureAvailability::featureName)
                        .toList())),
                Json.field("features", Json.array(report.features().stream()
                        .map(AvailabilityJson::renderRow).toList())));
    }

    /** One feature's row with the window context around it. */
    static String renderFeature(
            FeatureAvailability row, Instant from, Instant to) {
        return Json.object(
                Json.field("from", Json.string(from.toString())),
                Json.field("to", Json.string(to.toString())),
                Json.field("window_seconds",
                        seconds(Duration.between(from, to))),
                Json.field("feature", renderRow(row)));
    }

    static String renderRow(FeatureAvailability row) {
        return Json.object(
                Json.field("name", Json.string(row.featureName())),
                Json.field("derived", Boolean.toString(row.derived())),
                Json.field("entities", Json.value(row.entities())),
                Json.field("availability_rate",
                        Json.value(row.availabilityRate())),
                Json.field("present_rate", Json.value(row.presentRate())),
                Json.field("fresh_seconds", seconds(row.fresh())),
                Json.field("stale_seconds", seconds(row.stale())),
                Json.field("missing_seconds", seconds(row.missing())),
                Json.field("unavailable_seconds",
                        seconds(row.unavailable())),
                Json.field("gaps", Json.value(row.gaps())),
                Json.field("longest_gap_seconds",
                        seconds(row.longestGap())),
                Json.field("fully_covered", Json.value(row.fullyCovered())),
                Json.field("never_fresh", Json.value(row.neverFresh())),
                Json.field("entity_rows", Json.array(row.entityRows().stream()
                        .map(AvailabilityJson::renderEntity).toList())));
    }

    static String renderEntity(EntityAvailability row) {
        return Json.object(
                Json.field("entity_id", Json.string(row.entityId())),
                Json.field("availability_rate",
                        Json.value(row.availabilityRate())),
                Json.field("fresh_seconds", seconds(row.fresh())),
                Json.field("stale_seconds", seconds(row.stale())),
                Json.field("missing_seconds", seconds(row.missing())),
                Json.field("unavailable_seconds",
                        seconds(row.unavailable())),
                Json.field("gaps", Json.value(row.gaps())),
                Json.field("longest_gap_seconds",
                        seconds(row.longestGap())));
    }

    private static String seconds(Duration duration) {
        return Json.value(duration.toMillis() / 1000.0);
    }
}
