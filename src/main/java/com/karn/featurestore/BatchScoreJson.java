package com.karn.featurestore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The one JSON shape for a {@link BatchScoreResult}, shared by the
 * CLI command and the HTTP route so the two surfaces cannot drift:
 * the pinned view (or null for an ad-hoc list), the scoring instant,
 * the coverage summary first — a consumer should see how much of the
 * batch is substitutes before it reads a single row — then the rows
 * in supplied order, each naming its defaulted entries.
 */
final class BatchScoreJson {

    private BatchScoreJson() {
    }

    static String render(BatchScoreResult result) {
        List<String> counts = new ArrayList<>();
        for (Map.Entry<String, Integer> entry
                : result.defaultedCounts().entrySet()) {
            counts.add(Json.field(entry.getKey(),
                    Json.value(entry.getValue())));
        }
        List<String> rows = new ArrayList<>();
        for (BatchScoreRow row : result.rows()) {
            List<String> defaulted = row.features().names().stream()
                    .filter(row.features()::wasDefaulted).toList();
            rows.add(Json.object(
                    Json.field("entity_id", Json.string(row.entityId())),
                    Json.field("features",
                            Json.scalarObject(row.features().values())),
                    Json.field("defaulted", Json.stringArray(defaulted))));
        }
        return Json.object(
                Json.field("view", result.viewId().isEmpty()
                        ? "null" : Json.string(result.viewId())),
                Json.field("at", Json.string(result.at().toString())),
                Json.field("feature_names",
                        Json.stringArray(result.featureNames())),
                Json.field("entities", Json.value(result.size())),
                Json.field("fully_observed_rows",
                        Json.value(result.fullyObservedRows())),
                Json.field("fully_observed_rate",
                        Json.value(result.fullyObservedRate())),
                Json.field("defaulted_counts",
                        Json.object(counts.toArray(new String[0]))),
                Json.field("rows", Json.array(rows)));
    }
}
