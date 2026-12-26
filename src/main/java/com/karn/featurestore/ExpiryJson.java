package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;

/**
 * The one JSON shape for an {@link ExpiryForecast}, shared by the
 * CLI command and the HTTP routes so the two surfaces cannot drift:
 * the read instant and horizon, the pinned view (or null for an
 * ad-hoc list), the roll-up first — how many entries expire and when
 * the first one does, before any per-feature detail — then one row
 * per feature with its fresh/expiring/projected counts and the
 * expiring entities soonest first, each naming the limiting raw
 * feature to refresh.
 *
 * <p>Absent facts render as JSON {@code null}, never omitted: a
 * feature with nothing expiring has {@code "earliest_expiry":null},
 * and a consumer must not have to distinguish "absent" from "field
 * not in this version". Durations render as seconds (a number),
 * instants as ISO-8601 strings, matching the rest of the API.
 */
final class ExpiryJson {

    private ExpiryJson() {
    }

    static String render(ExpiryForecast forecast) {
        return Json.object(
                Json.field("at", Json.string(forecast.at().toString())),
                Json.field("horizon_seconds", seconds(forecast.horizon())),
                Json.field("horizon_end",
                        Json.string(forecast.horizonEnd().toString())),
                Json.field("view", forecast.viewId().isEmpty()
                        ? "null" : Json.string(forecast.viewId())),
                Json.field("entities", Json.value(forecast.entities())),
                Json.field("total_expiring",
                        Json.value(forecast.totalExpiring())),
                Json.field("earliest_expiry",
                        instant(forecast.earliestExpiry().orElse(null))),
                Json.field("mean_projected_fresh_rate",
                        Json.value(forecast.meanProjectedFreshRate())),
                Json.field("at_risk", Json.stringArray(forecast.atRisk()
                        .stream().map(FeatureExpiry::featureName).toList())),
                Json.field("features", Json.array(forecast.features().stream()
                        .map(ExpiryJson::renderRow).toList())));
    }

    /** One feature's row with the forecast context around it. */
    static String renderFeature(FeatureExpiry row, Instant at, Duration horizon) {
        return Json.object(
                Json.field("at", Json.string(at.toString())),
                Json.field("horizon_seconds", seconds(horizon)),
                Json.field("horizon_end", Json.string(at.plus(horizon).toString())),
                Json.field("feature", renderRow(row)));
    }

    static String renderRow(FeatureExpiry row) {
        return Json.object(
                Json.field("name", Json.string(row.featureName())),
                Json.field("derived", Boolean.toString(row.derived())),
                Json.field("entities", Json.value(row.entities())),
                Json.field("fresh", Json.value(row.fresh())),
                Json.field("expiring", Json.value(row.expiring())),
                Json.field("never_expires", Json.value(row.neverExpires())),
                Json.field("defaulted", Json.value(row.defaulted())),
                Json.field("fresh_rate", Json.value(row.freshRate())),
                Json.field("projected_fresh", Json.value(row.projectedFresh())),
                Json.field("projected_fresh_rate",
                        Json.value(row.projectedFreshRate())),
                Json.field("earliest_expiry",
                        instant(row.earliestExpiry().orElse(null))),
                Json.field("entries", Json.array(row.entries().stream()
                        .map(ExpiryJson::renderEntry).toList())));
    }

    static String renderEntry(ExpiringEntry entry) {
        return Json.object(
                Json.field("entity_id", Json.string(entry.entityId())),
                Json.field("feature", Json.string(entry.feature())),
                Json.field("derived", Boolean.toString(entry.derived())),
                Json.field("limiting_feature",
                        Json.string(entry.limitingFeature())),
                Json.field("event_time", instant(entry.eventTime())),
                Json.field("expires_at", instant(entry.expiresAt())),
                Json.field("remaining_seconds", seconds(entry.remaining())));
    }

    private static String instant(Instant instant) {
        return instant == null ? "null" : Json.string(instant.toString());
    }

    private static String seconds(Duration duration) {
        return Json.value(duration.toMillis() / 1000.0);
    }
}
