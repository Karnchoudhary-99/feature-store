package com.karn.featurestore;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Optional value constraints declared with a feature definition: a
 * numeric range (either bound may be open) or a categorical
 * allowed-value set. Constraints are part of the definition, so the
 * same rule that rejects a bad ingest also guards the declared
 * default and a derived feature's computed result — a value outside
 * the declared domain never reaches a model looking real.
 *
 * <p>Bounds are inclusive. Allowed values are kept sorted so every
 * rendering (error messages, discovery JSON, snapshots) is
 * deterministic. A boolean feature takes no constraints: its domain
 * is already exactly two values.
 *
 * @param min           inclusive numeric lower bound, or {@code null}
 * @param max           inclusive numeric upper bound, or {@code null}
 * @param allowedValues categorical domain; empty means unconstrained
 */
public record ValueConstraints(Double min, Double max, Set<String> allowedValues) {

    private static final ValueConstraints NONE = new ValueConstraints(null, null, Set.of());

    public ValueConstraints {
        if (min != null && !Double.isFinite(min)) {
            throw new IllegalArgumentException("constraint min must be finite, got " + min);
        }
        if (max != null && !Double.isFinite(max)) {
            throw new IllegalArgumentException("constraint max must be finite, got " + max);
        }
        if (min != null && max != null && min > max) {
            throw new IllegalArgumentException(
                    "constraint min " + min + " is above max " + max);
        }
        Objects.requireNonNull(allowedValues, "allowedValues");
        TreeSet<String> sorted = new TreeSet<>();
        for (String value : allowedValues) {
            Objects.requireNonNull(value, "allowed value");
            if (value.isBlank()) {
                throw new IllegalArgumentException("allowed values must not be blank");
            }
            if (value.contains("\n") || value.contains("\r")) {
                // Snapshots join the domain with newlines (the format is
                // flat JSON lines); a newline inside a value would not
                // round-trip, so refuse it at declaration time.
                throw new IllegalArgumentException(
                        "allowed value '" + value + "' must not contain a newline");
            }
            sorted.add(value);
        }
        allowedValues = Set.copyOf(sorted);
        // Keep iteration sorted for deterministic rendering.
        allowedValues = java.util.Collections.unmodifiableSet(sorted);
    }

    /** No constraints — the default for a plain definition. */
    public static ValueConstraints none() {
        return NONE;
    }

    /** Inclusive numeric range; either bound may be {@code null} (open). */
    public static ValueConstraints range(Double min, Double max) {
        return new ValueConstraints(min, max, Set.of());
    }

    /** Numeric value must be at least {@code min}. */
    public static ValueConstraints atLeast(double min) {
        return range(min, null);
    }

    /** Numeric value must be at most {@code max}. */
    public static ValueConstraints atMost(double max) {
        return range(null, max);
    }

    /** Categorical value must be one of {@code values} (at least one). */
    public static ValueConstraints allowed(String... values) {
        return allowed(java.util.List.of(values));
    }

    /** Categorical value must be one of {@code values} (at least one). */
    public static ValueConstraints allowed(Collection<String> values) {
        Objects.requireNonNull(values, "values");
        if (values.isEmpty()) {
            throw new IllegalArgumentException(
                    "allowed-value constraint needs at least one value");
        }
        return new ValueConstraints(null, null, Set.copyOf(values));
    }

    /** Whether this declares no constraint at all. */
    public boolean isEmpty() {
        return min == null && max == null && allowedValues.isEmpty();
    }

    /**
     * Checks the constraint kinds fit the feature type: ranges belong
     * to numeric features, allowed sets to categorical ones, and a
     * boolean takes neither.
     */
    public void validateFor(String featureName, FeatureType type) {
        boolean hasRange = min != null || max != null;
        if (hasRange && type != FeatureType.NUMERIC) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "' is " + type
                            + "; a numeric range constraint needs a NUMERIC feature");
        }
        if (!allowedValues.isEmpty() && type != FeatureType.CATEGORICAL) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "' is " + type
                            + "; an allowed-value constraint needs a CATEGORICAL feature");
        }
        if (hasRange && !allowedValues.isEmpty()) {
            throw new IllegalArgumentException(
                    "feature '" + featureName
                            + "' cannot declare both a range and an allowed-value set");
        }
    }

    /**
     * Checks one already type-normalized value against the domain.
     *
     * @throws IllegalArgumentException naming the feature, the value
     *                                  and the declared domain
     */
    public void check(String featureName, Object normalizedValue) {
        if (normalizedValue instanceof Double d) {
            if (min != null && d < min) {
                throw new IllegalArgumentException(
                        "feature '" + featureName + "': value " + d
                                + " is below the declared minimum " + min);
            }
            if (max != null && d > max) {
                throw new IllegalArgumentException(
                        "feature '" + featureName + "': value " + d
                                + " is above the declared maximum " + max);
            }
        }
        if (normalizedValue instanceof String s && !allowedValues.isEmpty()
                && !allowedValues.contains(s)) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "': value '" + s
                            + "' is not one of the declared values " + allowedValues);
        }
    }

    /** Short human-readable domain, e.g. {@code [0.0, 1.0]} or {@code one of [free, pro]}. */
    public String describe() {
        if (!allowedValues.isEmpty()) {
            return "one of " + allowedValues;
        }
        if (min != null && max != null) {
            return "[" + min + ", " + max + "]";
        }
        if (min != null) {
            return ">= " + min;
        }
        if (max != null) {
            return "<= " + max;
        }
        return "unconstrained";
    }
}
