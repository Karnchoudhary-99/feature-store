package com.karn.featurestore;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Distributions for a set of features over one window
 * {@code [from, to)}: one {@link FeatureDistribution} row per
 * feature, in the order requested (registration order for the whole
 * store, view order for a pinned view).
 *
 * @param from     window start, inclusive
 * @param to       window end, exclusive
 * @param viewId   pinned view id ({@code churn@v1}) when the report
 *                 covers exactly one view version, else {@code ""}
 * @param features one row per feature, in request order
 */
public record DistributionReport(
        Instant from, Instant to, String viewId, List<FeatureDistribution> features) {

    public DistributionReport {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(features, "features");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException(
                    "distribution window must satisfy from < to, got ["
                            + from + ", " + to + ")");
        }
        features = List.copyOf(features);
        for (FeatureDistribution row : features) {
            if (!row.from().equals(from) || !row.to().equals(to)) {
                throw new IllegalArgumentException(
                        "distribution row for '" + row.featureName() + "' covers ["
                                + row.from() + ", " + row.to()
                                + "), not the report's [" + from + ", " + to + ")");
            }
        }
        long distinct = features.stream()
                .map(FeatureDistribution::featureName).distinct().count();
        if (distinct != features.size()) {
            throw new IllegalArgumentException("distribution report names a feature twice");
        }
    }

    /** The row for one feature, if the report covers it. */
    public Optional<FeatureDistribution> feature(String featureName) {
        return features.stream()
                .filter(row -> row.featureName().equals(featureName))
                .findFirst();
    }

    /** Feature names covered, in report order. */
    public List<String> featureNames() {
        return features.stream().map(FeatureDistribution::featureName).toList();
    }

    /** Rows with no observation in the window, in report order. */
    public List<FeatureDistribution> emptyFeatures() {
        return features.stream().filter(row -> !row.observed()).toList();
    }

    /** One line for logs, then one line per feature. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("distributions [").append(from).append(", ").append(to).append(')')
                .append(viewId.isEmpty() ? "" : " for " + viewId)
                .append(": ").append(features.size()).append(" features");
        for (FeatureDistribution row : features) {
            out.append('\n').append("  ").append(row.summary());
        }
        return out.toString();
    }
}
