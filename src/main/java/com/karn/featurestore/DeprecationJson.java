package com.karn.featurestore;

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
