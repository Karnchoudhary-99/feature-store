package com.karn.featurestore;

/**
 * The one JSON shape for correlation, shared by the CLI command
 * and the HTTP routes so the two surfaces cannot drift. The report
 * leads with its scope — the instant, the pinned view (or null),
 * the numeric features paired and the non-numeric ones skipped by
 * name — then the pairs strongest first, so a consumer scanning
 * for redundancy reads the candidates before the noise.
 *
 * <p>Undefined coefficients render as JSON {@code null} beside
 * their {@code status}, never omitted and never 0: "insufficient
 * data" and "no relationship" are opposite findings and the wire
 * shape keeps them opposite. Every pair carries its paired count
 * and exclusion counts, so a coefficient computed from three
 * entities cannot masquerade as one computed from three thousand.
 */
final class CorrelationJson {

    private CorrelationJson() {
    }

    static String render(CorrelationReport report) {
        return Json.object(
                Json.field("at", Json.string(report.at().toString())),
                Json.field("view", report.viewId().isEmpty()
                        ? "null" : Json.string(report.viewId())),
                Json.field("feature_names",
                        Json.stringArray(report.featureNames())),
                Json.field("skipped_features",
                        Json.stringArray(report.skippedFeatures())),
                Json.field("entities", Json.value(report.entities())),
                Json.field("pair_count", Json.value(report.pairs().size())),
                Json.field("undefined_count",
                        Json.value(report.undefinedPairs().size())),
                Json.field("pairs", Json.array(report.pairs().stream()
                        .map(CorrelationJson::renderPair).toList())));
    }

    /** One pair on its own, with the instant it was judged at. */
    static String renderPairStandalone(FeatureCorrelation pair) {
        return Json.object(
                Json.field("at", Json.string(pair.at().toString())),
                Json.field("pair", renderPair(pair)));
    }

    static String renderPair(FeatureCorrelation pair) {
        return Json.object(
                Json.field("feature_a", Json.string(pair.featureA())),
                Json.field("feature_b", Json.string(pair.featureB())),
                Json.field("derived_a", Boolean.toString(pair.derivedA())),
                Json.field("derived_b", Boolean.toString(pair.derivedB())),
                Json.field("status", Json.string(pair.status().wireName())),
                Json.field("known_entities",
                        Json.value(pair.knownEntities())),
                Json.field("paired_entities",
                        Json.value(pair.pairedEntities())),
                Json.field("only_a", Json.value(pair.onlyA())),
                Json.field("only_b", Json.value(pair.onlyB())),
                Json.field("neither", Json.value(pair.neither())),
                Json.field("paired_rate", Json.value(pair.pairedRate())),
                Json.field("pearson", Json.value(pair.pearson())),
                Json.field("spearman", Json.value(pair.spearman())),
                Json.field("strength", pair.strength() == null
                        ? "null" : Json.string(pair.strength())),
                Json.field("direction", pair.direction() == null
                        ? "null" : Json.string(pair.direction())));
    }
}
