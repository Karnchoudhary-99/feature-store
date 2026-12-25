package com.karn.featurestore;

import java.util.List;
import java.util.Optional;

/**
 * The one JSON shape for a {@link FeatureDeprecation}, shared by
 * HTTP discovery and the CLI so the two surfaces cannot drift:
 * the reason, the replacement to move to (or {@code null}), and
 * when the feature was retired. An active feature renders as
 * {@code null} — the same convention constraints use — so a
 * consumer can tell "not deprecated" from "field missing".
 */
final class DeprecationJson {

    private DeprecationJson() {
    }

    static String render(Optional<FeatureDeprecation> deprecation) {
        return deprecation.map(DeprecationJson::render).orElse("null");
    }

    /** The retirement checklist as one JSON object, shared by HTTP and CLI. */
    static String renderUsageList(List<DeprecatedFeatureUsage> usage) {
        return Json.object(Json.field("deprecated",
                Json.array(usage.stream().map(DeprecationJson::renderUsage).toList())));
    }

    static String renderUsage(DeprecatedFeatureUsage usage) {
        return Json.object(
                Json.field("deprecation", render(usage.deprecation())),
                Json.field("still_in_use", Json.value(usage.stillInUse())),
                Json.field("direct_views", viewsJson(usage.directViews())),
                Json.field("affected_views", viewsJson(usage.affectedViews())));
    }

    private static String viewsJson(List<FeatureLineage.ViewUse> views) {
        return Json.array(views.stream().map(view -> Json.object(
                Json.field("view", Json.string(view.view())),
                Json.field("version", Json.value(view.version())),
                Json.field("id", Json.string(view.id())),
                Json.field("via_features", Json.stringArray(view.viaFeatures()))))
                .toList());
    }

    static String render(FeatureDeprecation deprecation) {
        return Json.object(
                Json.field("feature", Json.string(deprecation.feature())),
                Json.field("reason", Json.string(deprecation.reason())),
                Json.field("replacement", deprecation.replacement() == null
                        ? "null" : Json.string(deprecation.replacement())),
                Json.field("deprecated_at",
                        Json.string(deprecation.deprecatedAt().toString())));
    }
}
