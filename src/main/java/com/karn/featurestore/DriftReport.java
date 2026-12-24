package com.karn.featurestore;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Drift for a set of features between a baseline window and a
 * current window: one {@link FeatureDrift} row per feature, in the
 * order requested (registration order for the whole store, view
 * order for a pinned view), plus the roll-ups an operator alerts on.
 *
 * @param baselineFrom baseline window start, inclusive
 * @param baselineTo   baseline window end, exclusive
 * @param currentFrom  current window start, inclusive
 * @param currentTo    current window end, exclusive
 * @param viewId       pinned view id ({@code churn@v1}) when the
 *                     report covers exactly one view version, else
 *                     {@code ""}
 * @param features     one row per feature, in request order
 */
public record DriftReport(
        Instant baselineFrom,
        Instant baselineTo,
        Instant currentFrom,
        Instant currentTo,
        String viewId,
        List<FeatureDrift> features) {

    public DriftReport {
        Objects.requireNonNull(baselineFrom, "baselineFrom");
        Objects.requireNonNull(baselineTo, "baselineTo");
        Objects.requireNonNull(currentFrom, "currentFrom");
        Objects.requireNonNull(currentTo, "currentTo");
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(features, "features");
        if (!baselineFrom.isBefore(baselineTo) || !currentFrom.isBefore(currentTo)) {
            throw new IllegalArgumentException(
                    "drift windows must satisfy from < to, got baseline ["
                            + baselineFrom + ", " + baselineTo + ") current ["
                            + currentFrom + ", " + currentTo + ")");
        }
        features = List.copyOf(features);
        for (FeatureDrift row : features) {
            if (!row.baseline().from().equals(baselineFrom)
                    || !row.baseline().to().equals(baselineTo)
                    || !row.current().from().equals(currentFrom)
                    || !row.current().to().equals(currentTo)) {
                throw new IllegalArgumentException(
                        "drift row for '" + row.featureName()
                                + "' does not cover the report's windows");
            }
        }
        long distinct = features.stream().map(FeatureDrift::featureName).distinct().count();
        if (distinct != features.size()) {
            throw new IllegalArgumentException("drift report names a feature twice");
        }
    }

    /** The row for one feature, if the report covers it. */
    public Optional<FeatureDrift> feature(String featureName) {
        return features.stream()
                .filter(row -> row.featureName().equals(featureName))
                .findFirst();
    }

    /** Feature names covered, in report order. */
    public List<String> featureNames() {
        return features.stream().map(FeatureDrift::featureName).toList();
    }

    /**
     * Rows worst-first: highest PSI first, then name for stability.
     * Insufficient-data rows come first of all — a feature that
     * cannot be judged is the one to look at before the merely
     * shifted ones.
     */
    public List<FeatureDrift> worstFirst() {
        return features.stream()
                .sorted(Comparator
                        .comparing((FeatureDrift row) -> row.psi() != null)
                        .thenComparing(Comparator.comparingDouble(
                                (FeatureDrift row) ->
                                        row.psi() == null ? 0.0 : row.psi()).reversed())
                        .thenComparing(FeatureDrift::featureName))
                .toList();
    }

    /** Rows that moved at least moderately, worst first. */
    public List<FeatureDrift> drifted() {
        return worstFirst().stream().filter(FeatureDrift::drifted).toList();
    }

    /** Rows an empty window left unjudgeable, in report order. */
    public List<FeatureDrift> insufficientData() {
        return features.stream()
                .filter(row -> row.status() == FeatureDrift.Status.INSUFFICIENT_DATA)
                .toList();
    }

    /**
     * The alert list at a PSI threshold: rows scoring at or above
     * {@code minPsi}, worst first — plus every insufficient-data
     * row, because no verdict is not a passing verdict.
     */
    public List<FeatureDrift> alerts(double minPsi) {
        if (Double.isNaN(minPsi) || minPsi < 0) {
            throw new IllegalArgumentException(
                    "minPsi must be non-negative, got " + minPsi);
        }
        return worstFirst().stream()
                .filter(row -> row.psi() == null || row.psi() >= minPsi)
                .toList();
    }

    /** Whether nothing alerts at {@code minPsi}; see {@link #alerts}. */
    public boolean healthy(double minPsi) {
        return alerts(minPsi).isEmpty();
    }

    /** One line for logs, then one line per feature, worst first. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("drift [").append(baselineFrom).append(", ").append(baselineTo)
                .append(") -> [").append(currentFrom).append(", ").append(currentTo)
                .append(')')
                .append(viewId.isEmpty() ? "" : " for " + viewId)
                .append(": ").append(features.size()).append(" features, ")
                .append(drifted().size()).append(" drifted, ")
                .append(insufficientData().size()).append(" insufficient data");
        for (FeatureDrift row : worstFirst()) {
            out.append('\n').append("  ").append(row.summary());
        }
        return out.toString();
    }
}
