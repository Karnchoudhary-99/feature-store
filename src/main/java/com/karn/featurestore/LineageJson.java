package com.karn.featurestore;

import java.util.List;

/**
 * The one JSON shape for a {@link FeatureLineage}, shared by the
 * HTTP route and the CLI command so the two surfaces cannot drift:
 * upstream inputs, downstream dependents, and the direct/affected
 * view versions with the features the impact arrives through.
 */
final class LineageJson {

    private LineageJson() {
    }

    static String render(FeatureLineage lineage) {
        return Json.object(
                Json.field("feature", Json.string(lineage.feature())),
                Json.field("derived", Json.value(lineage.derived())),
                Json.field("depth", Json.value(lineage.depth())),
                Json.field("direct_inputs", Json.stringArray(lineage.directInputs())),
                Json.field("transitive_inputs",
                        Json.stringArray(lineage.transitiveInputs())),
                Json.field("raw_inputs", Json.stringArray(lineage.rawInputs())),
                Json.field("direct_dependents",
                        Json.stringArray(lineage.directDependents())),
                Json.field("transitive_dependents",
                        Json.stringArray(lineage.transitiveDependents())),
                Json.field("direct_views", viewsJson(lineage.directViews())),
                Json.field("affected_views", viewsJson(lineage.affectedViews())));
    }

    private static String viewsJson(List<FeatureLineage.ViewUse> views) {
        return Json.array(views.stream().map(view -> Json.object(
                Json.field("view", Json.string(view.view())),
                Json.field("version", Json.value(view.version())),
                Json.field("id", Json.string(view.id())),
                Json.field("via_features", Json.stringArray(view.viaFeatures()))))
                .toList());
    }
}
