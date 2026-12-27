package com.karn.featurestore;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The answer to a cohort search: which entities' <em>fresh
 * observed</em> values satisfied every predicate at one instant.
 *
 * <p>The counts keep the answer honest. {@code knownEntities} is
 * every entity the store knows; {@code evaluatedEntities} is those
 * fresh on every predicate feature, the only ones that could
 * match; {@code excludedEntities} is the rest — stale, missing or
 * unavailable on at least one predicate feature, so serving would
 * hand them a default. An excluded entity never matches, even when
 * its default would satisfy the predicate: a cohort built on
 * substitutes is a cohort of the default value, not of the
 * entities. {@code totalMatches} counts every match;
 * {@code matches} may hold fewer when a limit was given, and
 * {@link #truncated()} says so instead of letting a capped list
 * read as the whole cohort.
 *
 * @param at                 the instant judged, point-in-time
 * @param predicates         the conditions, AND-combined, in order
 * @param knownEntities      entities known to the store
 * @param evaluatedEntities  entities fresh on every predicate feature
 * @param excludedEntities   entities defaulted on at least one
 * @param totalMatches       matches before any limit
 * @param limit              the limit applied, or {@code null}
 * @param matches            matching entities, entity-id order
 */
public record CohortSearchResult(
        Instant at,
        List<CohortPredicate> predicates,
        int knownEntities,
        int evaluatedEntities,
        int excludedEntities,
        int totalMatches,
        Integer limit,
        List<CohortMatch> matches) {

    public CohortSearchResult {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(predicates, "predicates");
        Objects.requireNonNull(matches, "matches");
        if (predicates.isEmpty()) {
            throw new IllegalArgumentException(
                    "a cohort search needs at least one predicate; "
                            + "an empty search would match everyone "
                            + "and say nothing");
        }
        if (new HashSet<>(predicates).size() != predicates.size()) {
            throw new IllegalArgumentException(
                    "duplicate cohort predicate in " + predicates);
        }
        if (knownEntities < 0 || evaluatedEntities < 0
                || excludedEntities < 0 || totalMatches < 0) {
            throw new IllegalArgumentException(
                    "cohort counts must not be negative");
        }
        if (evaluatedEntities + excludedEntities != knownEntities) {
            throw new IllegalArgumentException(
                    "evaluated (" + evaluatedEntities + ") + excluded ("
                            + excludedEntities + ") must equal known ("
                            + knownEntities + ")");
        }
        if (totalMatches > evaluatedEntities) {
            throw new IllegalArgumentException(
                    "totalMatches (" + totalMatches
                            + ") cannot exceed evaluatedEntities ("
                            + evaluatedEntities + ")");
        }
        if (limit != null && limit < 1) {
            throw new IllegalArgumentException(
                    "cohort limit must be positive, got " + limit);
        }
        int expectedShown = limit == null
                ? totalMatches : Math.min(limit, totalMatches);
        if (matches.size() != expectedShown) {
            throw new IllegalArgumentException(
                    "matches holds " + matches.size() + " entities but "
                            + expectedShown + " should be shown (total "
                            + totalMatches + ", limit " + limit + ")");
        }
        Set<String> features = new LinkedHashSet<>();
        for (CohortPredicate predicate : predicates) {
            features.add(predicate.feature());
        }
        String previous = null;
        for (CohortMatch match : matches) {
            if (!match.values().keySet().equals(features)) {
                throw new IllegalArgumentException(
                        "match " + match.entityId() + " carries values for "
                                + match.values().keySet()
                                + ", not the predicate features " + features);
            }
            if (previous != null && match.entityId().compareTo(previous) <= 0) {
                throw new IllegalArgumentException(
                        "matches must be in entity-id order without "
                                + "duplicates: '" + previous + "' then '"
                                + match.entityId() + "'");
            }
            previous = match.entityId();
        }
        predicates = List.copyOf(predicates);
        matches = List.copyOf(matches);
    }

    /** Whether a limit hid some matches from {@code matches}. */
    public boolean truncated() {
        return matches.size() < totalMatches;
    }

    /** Matching entity ids, in order — the cohort itself. */
    public List<String> entityIds() {
        return matches.stream().map(CohortMatch::entityId).toList();
    }

    /** Matches as a share of every known entity, 0 when none known. */
    public double matchedRate() {
        return knownEntities == 0 ? 0.0
                : (double) totalMatches / knownEntities;
    }

    /** Matches as a share of evaluated entities, 0 when none evaluated. */
    public double matchedRateOfEvaluated() {
        return evaluatedEntities == 0 ? 0.0
                : (double) totalMatches / evaluatedEntities;
    }

    /** Multi-line human summary, counts first, then the matches. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("cohort at ").append(at).append(" where ");
        for (int i = 0; i < predicates.size(); i++) {
            if (i > 0) {
                out.append(" and ");
            }
            out.append(predicates.get(i).summary());
        }
        out.append(": ").append(totalMatches).append(" of ")
                .append(knownEntities).append(" entities matched (")
                .append(evaluatedEntities).append(" evaluated, ")
                .append(excludedEntities).append(" excluded as defaulted");
        if (truncated()) {
            out.append(", showing first ").append(matches.size());
        }
        out.append(')');
        for (CohortMatch match : matches) {
            out.append('\n').append("  ").append(match.summary());
        }
        return out.toString();
    }
}
