package com.karn.featurestore;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The outcome of scoring a batch of entities at one instant: one row
 * per entity, in the order the entities were supplied, all assembled
 * against the same feature contract at the same instant.
 *
 * <p>{@code viewId} records the pinned view the features came from
 * (e.g. {@code churn@v2}), or is empty for an ad-hoc feature list —
 * the same audit contract as a training set. The summary numbers
 * ({@link #fullyObservedRows()}, {@link #defaultedCounts()}) exist so
 * a batch job can refuse to score on substitutes: a run where half
 * the rows defaulted the same feature is a data problem wearing a
 * model's clothes, and it should be visible before predictions are.
 */
public record BatchScoreResult(String viewId, Instant at,
        List<String> featureNames, List<BatchScoreRow> rows) {

    public BatchScoreResult {
        viewId = viewId == null ? "" : viewId;
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(featureNames, "featureNames");
        Objects.requireNonNull(rows, "rows");
        if (featureNames.isEmpty()) {
            throw new IllegalArgumentException(
                    "a batch score needs at least one feature");
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException(
                    "a batch score needs at least one entity");
        }
        featureNames = List.copyOf(featureNames);
        rows = List.copyOf(rows);
        for (BatchScoreRow row : rows) {
            if (!row.features().names().equals(featureNames)) {
                throw new IllegalArgumentException(
                        "batch row for '" + row.entityId() + "' has features "
                                + row.features().names() + ", expected "
                                + featureNames);
            }
        }
    }

    public int size() {
        return rows.size();
    }

    /** Rows where every entry is a real served value, none defaulted. */
    public int fullyObservedRows() {
        int count = 0;
        for (BatchScoreRow row : rows) {
            if (row.fullyObserved()) {
                count++;
            }
        }
        return count;
    }

    /** Fraction of rows fully observed, in [0, 1]. */
    public double fullyObservedRate() {
        return (double) fullyObservedRows() / rows.size();
    }

    /**
     * How many rows had to default each feature (missing or stale at
     * the scoring instant), in feature order — every feature present,
     * zero included, so "no defaults" is stated, not implied.
     */
    public Map<String, Integer> defaultedCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String feature : featureNames) {
            counts.put(feature, 0);
        }
        for (BatchScoreRow row : rows) {
            for (String feature : row.features().defaulted()) {
                counts.merge(feature, 1, Integer::sum);
            }
        }
        return Collections.unmodifiableMap(counts);
    }

    /** One-line human summary, for logs and the demo. */
    public String summary() {
        return "scored " + rows.size() + " entities"
                + (viewId.isEmpty() ? "" : " against " + viewId)
                + " at " + at + ": " + fullyObservedRows() + "/"
                + rows.size() + " fully observed, defaulted "
                + defaultedCounts();
    }
}
