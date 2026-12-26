package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;

/**
 * The one JSON shape for a {@link VectorExplanation}, shared by the
 * CLI command and the HTTP routes so the two surfaces cannot drift:
 * the entity, the pinned view (or null for an ad-hoc list), the read
 * instant, the coverage summary first — a consumer should see how
 * much of the vector is substitutes before it reads a single entry —
 * then the entries in serving order, each with its status, the value
 * served, the observed value behind it (null when there is none),
 * the event/age/TTL/expiry that decided it, the detail sentence,
 * and, for a derived feature, its inputs' explanations nested the
 * same way.
 *
 * <p>Absent facts render as JSON {@code null}, never omitted: a
 * missing entry's {@code event_time} being null is the information,
 * and a consumer must not have to distinguish "absent" from "field
 * not in this version". Ages and TTLs render as seconds (a number),
 * instants as ISO-8601 strings, matching the rest of the API.
 */
final class ExplanationJson {

    private ExplanationJson() {
    }

    static String render(VectorExplanation explanation) {
        return Json.object(
                Json.field("entity_id", Json.string(explanation.entityId())),
                Json.field("view", explanation.viewId().isEmpty()
                        ? "null" : Json.string(explanation.viewId())),
                Json.field("at", Json.string(explanation.at().toString())),
                Json.field("feature_names",
                        Json.stringArray(explanation.names())),
                Json.field("observed_count",
                        Json.value(explanation.observedCount())),
                Json.field("fully_observed",
                        Boolean.toString(explanation.fullyObserved())),
                Json.field("defaulted",
                        Json.stringArray(explanation.defaultedNames())),
                Json.field("entries", Json.array(explanation.entries().stream()
                        .map(ExplanationJson::renderEntry).toList())));
    }

    static String renderEntry(FeatureExplanation entry) {
        return Json.object(
                Json.field("feature", Json.string(entry.feature())),
                Json.field("status", Json.string(entry.status().wireName())),
                Json.field("value", Json.value(entry.value())),
                Json.field("observed_value", Json.value(entry.observedValue())),
                Json.field("default_value", Json.value(entry.defaultValue())),
                Json.field("defaulted", Boolean.toString(entry.defaulted())),
                Json.field("derived", Boolean.toString(entry.derived())),
                Json.field("deprecated", Boolean.toString(entry.deprecated())),
                Json.field("event_time", instant(entry.eventTime())),
                Json.field("age_seconds", seconds(entry.age())),
                Json.field("ttl_seconds", seconds(entry.ttl())),
                Json.field("expires_at", instant(entry.expiresAt())),
                Json.field("next_event_time", instant(entry.nextEventTime())),
                Json.field("detail", Json.string(entry.detail())),
                Json.field("inputs", Json.array(entry.inputs().stream()
                        .map(ExplanationJson::renderEntry).toList())));
    }

    private static String instant(Instant instant) {
        return instant == null ? "null" : Json.string(instant.toString());
    }

    private static String seconds(Duration duration) {
        return duration == null
                ? "null"
                : Json.value(duration.toMillis() / 1000.0);
    }
}
