package com.karn.featurestore;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A freshness report over a set of features at one instant: one
 * {@link FeatureFreshness} row per feature, in the order requested
 * (registration order for the whole store, view order for a pinned
 * view), plus the roll-ups an operator actually alerts on.
 *
 * <p>The report is point-in-time, like everything else in the store:
 * it judges the values that were true at {@link #at()}, so the same
 * report can be rebuilt for a past incident ("was the pipeline
 * already stale when the model started defaulting?") and future
 * values never flatter it.
 *
 * @param at       the instant judged
 * @param viewId   pinned view id ({@code churn@v1}) when the report
 *                 covers exactly one view version, else {@code ""}
 * @param entities known entities judged (the same for every row)
 * @param features one row per feature, in request order
 */
public record FreshnessReport(
        Instant at, String viewId, int entities, List<FeatureFreshness> features) {

    public FreshnessReport {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(features, "features");
        if (entities < 0) {
            throw new IllegalArgumentException("entities must not be negative");
        }
        features = List.copyOf(features);
        for (FeatureFreshness row : features) {
            if (row.entities() != entities) {
                throw new IllegalArgumentException(
                        "freshness row for '" + row.featureName() + "' judged "
                                + row.entities() + " entities, not the report's "
                                + entities);
            }
        }
        long distinct = features.stream().map(FeatureFreshness::featureName).distinct().count();
        if (distinct != features.size()) {
            throw new IllegalArgumentException("freshness report names a feature twice");
        }
    }

    /** The row for one feature, if the report covers it. */
    public Optional<FeatureFreshness> feature(String featureName) {
        return features.stream()
                .filter(row -> row.featureName().equals(featureName))
                .findFirst();
    }

    /** Feature names covered, in report order. */
    public List<String> featureNames() {
        return features.stream().map(FeatureFreshness::featureName).toList();
    }

    /** Rows worst-first: lowest fresh rate, then name for stability. */
    public List<FeatureFreshness> worstFirst() {
        return features.stream()
                .sorted(Comparator.comparingDouble(FeatureFreshness::freshRate)
                        .thenComparing(FeatureFreshness::featureName))
                .toList();
    }

    /**
     * Rows whose fresh rate is below {@code minFreshRate} (0–1),
     * worst first — the alert list. A feature at exactly the
     * threshold is not alerting; an empty store alerts on everything
     * above a zero threshold, because no coverage is not coverage.
     */
    public List<FeatureFreshness> alerts(double minFreshRate) {
        if (Double.isNaN(minFreshRate) || minFreshRate < 0.0 || minFreshRate > 1.0) {
            throw new IllegalArgumentException(
                    "minFreshRate must be between 0 and 1, got " + minFreshRate);
        }
        return worstFirst().stream()
                .filter(row -> row.freshRate() < minFreshRate)
                .toList();
    }

    /** Whether every covered feature meets {@code minFreshRate}. */
    public boolean healthy(double minFreshRate) {
        return alerts(minFreshRate).isEmpty();
    }

    /** Features with at least one stale entity, in report order. */
    public List<FeatureFreshness> staleFeatures() {
        return features.stream().filter(row -> row.stale() > 0).toList();
    }

    /** Features with at least one missing entity, in report order. */
    public List<FeatureFreshness> missingFeatures() {
        return features.stream().filter(row -> row.missing() > 0).toList();
    }

    /**
     * Whether serving would default nothing: every feature fresh for
     * every entity. Vacuously true with no features; false with
     * features but no entities, since nothing is covered.
     */
    public boolean fullyFresh() {
        return features.stream()
                .allMatch(row -> row.entities() > 0 && row.fresh() == row.entities());
    }

    /** Mean fresh rate across covered features; 0 when none covered. */
    public double meanFreshRate() {
        return features.isEmpty()
                ? 0.0
                : features.stream().mapToDouble(FeatureFreshness::freshRate).average()
                        .orElse(0.0);
    }

    /** One line for logs, then one line per feature, worst first. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("freshness at ").append(at)
                .append(viewId.isEmpty() ? "" : " for " + viewId)
                .append(": ").append(features.size()).append(" features, ")
                .append(entities).append(" entities, mean fresh ")
                .append(Math.round(meanFreshRate() * 100)).append('%');
        for (FeatureFreshness row : worstFirst()) {
            out.append('\n').append("  ").append(row.summary());
        }
        return out.toString();
    }
}
