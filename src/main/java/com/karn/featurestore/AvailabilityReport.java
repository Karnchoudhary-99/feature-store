package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An availability report over a set of features across a window
 * {@code [from, to)}: one {@link FeatureAvailability} row per
 * feature, in the order requested (registration order for the whole
 * store, view order for a pinned view), plus the roll-ups an
 * operator alerts on after an incident — how much of the window
 * serving actually served real values, and where the gaps were.
 *
 * <p>Where {@link FreshnessReport} samples one instant and
 * {@link ExpiryForecast} looks ahead from one, this integrates the
 * same fresh/stale/missing/unavailable judgement over the whole
 * window, so an outage that started and recovered between two
 * freshness checks is still measured. Judgement is point-in-time
 * throughout: a value counts from its event time, never before.
 *
 * @param from     window start, inclusive
 * @param to       window end, exclusive; must be after {@code from}
 * @param viewId   pinned view id ({@code churn@v1}) when the report
 *                 covers exactly one view version, else {@code ""}
 * @param entities known entities judged (the same for every row)
 * @param features one row per feature, in request order
 */
public record AvailabilityReport(
        Instant from,
        Instant to,
        String viewId,
        int entities,
        List<FeatureAvailability> features) {

    public AvailabilityReport {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!to.isAfter(from)) {
            throw new IllegalArgumentException(
                    "availability window must satisfy from < to, got ["
                            + from + ", " + to + ")");
        }
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(features, "features");
        if (entities < 0) {
            throw new IllegalArgumentException("entities must not be negative");
        }
        features = List.copyOf(features);
        Duration window = Duration.between(from, to);
        for (FeatureAvailability row : features) {
            if (row.entities() != entities) {
                throw new IllegalArgumentException(
                        "availability row for '" + row.featureName() + "' judged "
                                + row.entities() + " entities, not the report's "
                                + entities);
            }
            if (!row.window().equals(window)) {
                throw new IllegalArgumentException(
                        "availability row for '" + row.featureName()
                                + "' judged window " + row.window()
                                + ", not the report's " + window);
            }
        }
        long distinct = features.stream()
                .map(FeatureAvailability::featureName).distinct().count();
        if (distinct != features.size()) {
            throw new IllegalArgumentException(
                    "availability report names a feature twice");
        }
    }

    /** Length of the window judged. */
    public Duration window() {
        return Duration.between(from, to);
    }

    /** The row for one feature, if the report covers it. */
    public Optional<FeatureAvailability> feature(String featureName) {
        return features.stream()
                .filter(row -> row.featureName().equals(featureName))
                .findFirst();
    }

    /** Feature names covered, in report order. */
    public List<String> featureNames() {
        return features.stream().map(FeatureAvailability::featureName).toList();
    }

    /** Rows worst-first: lowest availability, then name for stability. */
    public List<FeatureAvailability> worstFirst() {
        return features.stream()
                .sorted(Comparator
                        .comparingDouble(FeatureAvailability::availabilityRate)
                        .thenComparing(FeatureAvailability::featureName))
                .toList();
    }

    /**
     * Rows whose availability rate is below {@code minAvailabilityRate}
     * (0–1), worst first — the alert list. A feature exactly at the
     * threshold is not alerting; an empty store alerts on everything
     * above a zero threshold, because no coverage is not coverage.
     */
    public List<FeatureAvailability> alerts(double minAvailabilityRate) {
        if (Double.isNaN(minAvailabilityRate)
                || minAvailabilityRate < 0.0 || minAvailabilityRate > 1.0) {
            throw new IllegalArgumentException(
                    "minAvailabilityRate must be between 0 and 1, got "
                            + minAvailabilityRate);
        }
        return worstFirst().stream()
                .filter(row -> row.availabilityRate() < minAvailabilityRate)
                .toList();
    }

    /** Whether every covered feature meets {@code minAvailabilityRate}. */
    public boolean healthy(double minAvailabilityRate) {
        return alerts(minAvailabilityRate).isEmpty();
    }

    /** Features with at least one outage gap, worst first. */
    public List<FeatureAvailability> gappedFeatures() {
        return worstFirst().stream().filter(row -> row.gaps() > 0).toList();
    }

    /** Outage gaps summed over every covered feature and entity. */
    public int totalGaps() {
        return features.stream().mapToInt(FeatureAvailability::gaps).sum();
    }

    /** Worst single outage gap anywhere in the report. */
    public Duration longestGap() {
        return features.stream().map(FeatureAvailability::longestGap)
                .max(Comparator.naturalOrder()).orElse(Duration.ZERO);
    }

    /**
     * Whether serving defaulted nothing at any point in the window:
     * every feature fresh for every entity throughout. Vacuously
     * true with no features; false with features but no entities,
     * since nothing was covered.
     */
    public boolean fullyAvailable() {
        return features.stream().allMatch(FeatureAvailability::fullyAvailable);
    }

    /** Mean availability rate across covered features; 0 when none. */
    public double meanAvailabilityRate() {
        return features.isEmpty()
                ? 0.0
                : features.stream()
                        .mapToDouble(FeatureAvailability::availabilityRate)
                        .average().orElse(0.0);
    }

    /** One line for logs, then one line per feature, worst first. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("availability [").append(from).append(", ").append(to)
                .append(')')
                .append(viewId.isEmpty() ? "" : " for " + viewId)
                .append(": ").append(features.size()).append(" features, ")
                .append(entities).append(" entities, mean availability ")
                .append(Math.round(meanAvailabilityRate() * 100)).append('%')
                .append(", ").append(totalGaps()).append(" gap(s)");
        for (FeatureAvailability row : worstFirst()) {
            out.append('\n').append("  ").append(row.summary());
        }
        return out.toString();
    }
}
