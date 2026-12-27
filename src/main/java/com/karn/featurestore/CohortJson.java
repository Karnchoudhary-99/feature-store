package com.karn.featurestore;

/**
 * The one JSON shape for cohort search, shared by the CLI command
 * and the HTTP route so the two surfaces cannot drift. The result
 * leads with the question — the instant and the predicates as
 * judged — then the honest counts (known / evaluated / excluded /
 * total matches, truncation stated), then the matches with the
 * fresh values that satisfied the predicates, so a consumer never
 * has to guess whether a short list is the whole cohort or a
 * capped one, or whether defaults slipped in.
 */
final class CohortJson {

    private CohortJson() {
    }

    static String render(CohortSearchResult result) {
        return Json.object(
                Json.field("at", Json.string(result.at().toString())),
                Json.field("predicates", Json.array(result.predicates()
                        .stream().map(CohortJson::renderPredicate).toList())),
                Json.field("known_entities",
                        Json.value(result.knownEntities())),
                Json.field("evaluated_entities",
                        Json.value(result.evaluatedEntities())),
                Json.field("excluded_entities",
                        Json.value(result.excludedEntities())),
                Json.field("total_matches",
                        Json.value(result.totalMatches())),
                Json.field("matched_rate", Json.value(result.matchedRate())),
                Json.field("matched_rate_of_evaluated",
                        Json.value(result.matchedRateOfEvaluated())),
                Json.field("limit", result.limit() == null
                        ? "null" : Json.value(result.limit())),
                Json.field("truncated",
                        Boolean.toString(result.truncated())),
                Json.field("entity_ids",
                        Json.stringArray(result.entityIds())),
                Json.field("matches", Json.array(result.matches().stream()
                        .map(CohortJson::renderMatch).toList())));
    }

    static String renderPredicate(CohortPredicate predicate) {
        return Json.object(
                Json.field("feature", Json.string(predicate.feature())),
                Json.field("operator",
                        Json.string(predicate.operator().wireName())),
                Json.field("value", Json.value(predicate.value())));
    }

    static String renderMatch(CohortMatch match) {
        return Json.object(
                Json.field("entity_id", Json.string(match.entityId())),
                Json.field("values", Json.scalarObject(match.values())));
    }
}
