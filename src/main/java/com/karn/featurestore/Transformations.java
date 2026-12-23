package com.karn.featurestore;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Built-in {@link Transformation}s for the shapes feature engineering
 * reaches for again and again, so a derived feature is usually one
 * line instead of a hand-written lambda:
 *
 * <pre>{@code
 * store.registerDerived(new DerivedFeature(
 *         new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
 *         List.of("spend_7d", "txn_count_7d"),
 *         Transformations.ratio("spend_7d", "txn_count_7d")));
 * }</pre>
 *
 * <p>The names handed to a factory must be listed as the derived
 * feature's inputs — that list is what the store resolves (and what
 * makes a missing or stale input default the derived feature instead
 * of computing from a substitute). A factory that cannot compute a
 * meaningful value for the inputs it got — division by zero, a
 * non-numeric input — throws, and the store treats the derived
 * feature as unavailable for that read (declared default, named as
 * defaulted) rather than serving a fabricated number.
 */
public final class Transformations {

    private Transformations() {
    }

    /** {@code numerator / denominator}; zero denominator is unavailable, never Infinity. */
    public static Transformation ratio(String numerator, String denominator) {
        Objects.requireNonNull(numerator, "numerator");
        Objects.requireNonNull(denominator, "denominator");
        return inputs -> {
            double den = numeric(inputs, denominator);
            if (den == 0.0) {
                throw new IllegalArgumentException(
                        "ratio denominator '" + denominator + "' is zero");
            }
            return numeric(inputs, numerator) / den;
        };
    }

    /** {@code left - right} (growth, delta, balance change). */
    public static Transformation difference(String left, String right) {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        return inputs -> numeric(inputs, left) - numeric(inputs, right);
    }

    /** Sum of the named numeric inputs. */
    public static Transformation sum(List<String> names) {
        List<String> copy = checkedNames(names);
        return inputs -> {
            double total = 0.0;
            for (String name : copy) {
                total += numeric(inputs, name);
            }
            return total;
        };
    }

    /** Product of the named numeric inputs (interaction terms). */
    public static Transformation product(List<String> names) {
        List<String> copy = checkedNames(names);
        return inputs -> {
            double total = 1.0;
            for (String name : copy) {
                total *= numeric(inputs, name);
            }
            return total;
        };
    }

    /**
     * {@code log(1 + x)} — compresses heavy-tailed counts and amounts
     * so a few huge values cannot dominate a model. Negative inputs
     * are unavailable rather than silently producing NaN.
     */
    public static Transformation log1p(String name) {
        Objects.requireNonNull(name, "name");
        return inputs -> {
            double value = numeric(inputs, name);
            if (value < 0.0) {
                throw new IllegalArgumentException(
                        "log1p input '" + name + "' must not be negative, got " + value);
            }
            return Math.log1p(value);
        };
    }

    /** Winsorizes {@code name} into {@code [min, max]}. */
    public static Transformation clamp(String name, double min, double max) {
        Objects.requireNonNull(name, "name");
        if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) {
            throw new IllegalArgumentException(
                    "clamp bounds must be finite with min <= max, got [" + min + ", " + max + "]");
        }
        return inputs -> Math.min(max, Math.max(min, numeric(inputs, name)));
    }

    /**
     * Boolean flag: {@code name >= threshold} (exactly at the
     * threshold counts). Declare the derived feature BOOLEAN.
     */
    public static Transformation isAtLeast(String name, double threshold) {
        Objects.requireNonNull(name, "name");
        if (!Double.isFinite(threshold)) {
            throw new IllegalArgumentException(
                    "threshold must be finite, got " + threshold);
        }
        return inputs -> numeric(inputs, name) >= threshold;
    }

    /**
     * Maps a categorical input through a fixed table — plan to tier,
     * country to region. A value with no entry yields {@code fallback}
     * when one is given; with a {@code null} fallback it is
     * unavailable, so a new category surfaces as a defaulted feature
     * instead of being quietly bucketed. Declare the derived feature
     * CATEGORICAL.
     */
    public static Transformation mapCategory(
            String name, Map<String, String> mapping, String fallback) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(mapping, "mapping");
        if (mapping.isEmpty()) {
            throw new IllegalArgumentException("mapping must not be empty");
        }
        Map<String, String> copy = Map.copyOf(mapping);
        return inputs -> {
            Object value = inputs.get(name);
            if (!(value instanceof String category)) {
                throw new IllegalArgumentException(
                        "input '" + name + "' must be categorical, got "
                                + (value == null ? "no value (is it listed as an input?)"
                                        : value.getClass().getSimpleName()
                                                + " (" + value + ")"));
            }
            String mapped = copy.get(category);
            if (mapped != null) {
                return mapped;
            }
            if (fallback != null) {
                return fallback;
            }
            throw new IllegalArgumentException(
                    "no mapping for '" + name + "' value '" + category + "'");
        };
    }

    private static List<String> checkedNames(List<String> names) {
        Objects.requireNonNull(names, "names");
        if (names.isEmpty()) {
            throw new IllegalArgumentException("at least one input name is required");
        }
        names.forEach(name -> Objects.requireNonNull(name, "input name"));
        return List.copyOf(names);
    }

    private static double numeric(Map<String, Object> inputs, String name) {
        Object value = inputs.get(name);
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(
                    "input '" + name + "' must be numeric, got "
                            + (value == null ? "no value (is it listed as an input?)"
                                    : value.getClass().getSimpleName() + " (" + value + ")"));
        }
        return number.doubleValue();
    }
}
