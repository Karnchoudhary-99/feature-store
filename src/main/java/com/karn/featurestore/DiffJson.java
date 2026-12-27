package com.karn.featurestore;

import java.time.Instant;

/**
 * The one JSON shape for a {@link VectorDiff}, shared by the CLI
 * command and the HTTP routes so the two surfaces cannot drift: the
 * entity, the pinned view (or null for an ad-hoc list), the two
 * instants, the change summary first — a consumer should see how
 * much moved, and whether anything became a substitute, before it
 * reads a single entry — then the changes in serving order.
 *
 * <p>Absent facts render as JSON {@code null}, never omitted: a
 * missing side's {@code before_event_time} and a non-numeric (or
 * defaulted) entry's {@code numeric_delta} are explicit nulls, so a
 * consumer never has to distinguish "absent" from "field not in
 * this version". Instants render as ISO-8601 strings, matching the
 * rest of the API.
 */
final class DiffJson {

    private DiffJson() {
    }

    static String render(VectorDiff diff) {
        return Json.object(
                Json.field("entity_id", Json.string(diff.entityId())),
                Json.field("view", diff.viewId().isEmpty()
                        ? "null" : Json.string(diff.viewId())),
                Json.field("from", Json.string(diff.from().toString())),
                Json.field("to", Json.string(diff.to().toString())),
                Json.field("feature_names", Json.stringArray(diff.names())),
                Json.field("changed_count", Json.value(diff.changedCount())),
                Json.field("unchanged", Boolean.toString(diff.unchanged())),
                Json.field("became_defaulted", Json.stringArray(
                        diff.namesOfKind(ChangeKind.BECAME_DEFAULTED))),
                Json.field("became_observed", Json.stringArray(
                        diff.namesOfKind(ChangeKind.BECAME_OBSERVED))),
                Json.field("changes", Json.array(diff.changes().stream()
                        .map(DiffJson::renderChange).toList())));
    }

    static String renderChange(FeatureChange change) {
        return Json.object(
                Json.field("feature", Json.string(change.feature())),
                Json.field("kind", Json.string(change.kind().wireName())),
                Json.field("before_value", Json.value(change.beforeValue())),
                Json.field("after_value", Json.value(change.afterValue())),
                Json.field("before_status",
                        Json.string(change.beforeStatus().wireName())),
                Json.field("after_status",
                        Json.string(change.afterStatus().wireName())),
                Json.field("before_event_time",
                        instant(change.beforeEventTime())),
                Json.field("after_event_time",
                        instant(change.afterEventTime())),
                Json.field("derived", Boolean.toString(change.derived())),
                Json.field("deprecated",
                        Boolean.toString(change.deprecated())),
                Json.field("served_value_changed",
                        Boolean.toString(change.servedValueChanged())),
                Json.field("status_changed",
                        Boolean.toString(change.statusChanged())),
                Json.field("refreshed", Boolean.toString(change.refreshed())),
                Json.field("numeric_delta", Json.value(change.numericDelta())));
    }

    private static String instant(Instant instant) {
        return instant == null ? "null" : Json.string(instant.toString());
    }
}
