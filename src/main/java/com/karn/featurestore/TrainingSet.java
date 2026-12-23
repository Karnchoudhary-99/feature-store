package com.karn.featurestore;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A built training set: labelled examples joined to point-in-time
 * feature vectors, in the order the examples were supplied (the same
 * entity may appear many times at different label times — that is the
 * normal shape of training data, not a duplicate to drop).
 *
 * <p>{@code viewId} records the pinned view the features came from
 * (e.g. {@code churn@v1}), or is empty when the set was built from an
 * ad-hoc feature list. Recording it is what lets a later audit prove
 * which feature contract a model was trained against.
 */
public record TrainingSet(String viewId, List<String> featureNames, List<TrainingRow> rows) {

    public TrainingSet {
        viewId = viewId == null ? "" : viewId;
        Objects.requireNonNull(featureNames, "featureNames");
        Objects.requireNonNull(rows, "rows");
        if (featureNames.isEmpty()) {
            throw new IllegalArgumentException("a training set needs at least one feature");
        }
        featureNames = List.copyOf(featureNames);
        rows = List.copyOf(rows);
        for (TrainingRow row : rows) {
            if (!row.features().names().equals(featureNames)) {
                throw new IllegalArgumentException(
                        "training row for '" + row.entityId() + "' has features "
                                + row.features().names() + ", expected " + featureNames);
            }
        }
    }

    public int size() {
        return rows.size();
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }

    /**
     * How many rows had to default each feature (missing or stale at
     * the label time), in feature order. A feature defaulted in most
     * rows is barely training data at all — this is the number that
     * says so before the model does.
     */
    public Map<String, Integer> defaultedCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String feature : featureNames) {
            counts.put(feature, 0);
        }
        for (TrainingRow row : rows) {
            for (String feature : row.features().defaulted()) {
                counts.merge(feature, 1, Integer::sum);
            }
        }
        return Collections.unmodifiableMap(counts);
    }

    /** Fraction of rows (0.0–1.0) in which {@code featureName} was defaulted. */
    public double defaultRate(String featureName) {
        if (!featureNames.contains(featureName)) {
            throw new IllegalArgumentException(
                    "unknown feature '" + featureName + "' (features are " + featureNames + ")");
        }
        if (rows.isEmpty()) {
            return 0.0;
        }
        return (double) defaultedCounts().get(featureName) / rows.size();
    }

    /** Rows in which every feature was a real, fresh observation. */
    public int fullyObservedRows() {
        int count = 0;
        for (TrainingRow row : rows) {
            if (row.features().defaulted().isEmpty()) {
                count++;
            }
        }
        return count;
    }
}
