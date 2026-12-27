package com.karn.featurestore;

import java.util.Objects;

/**
 * One condition of a cohort search: {@code spend_7d >= 30},
 * {@code plan = pro}. Several predicates combine with AND, and the
 * same feature may appear twice to bound a range
 * ({@code spend_7d >= 30} and {@code spend_7d < 100}).
 *
 * <p>The value is validated against the feature's definition when
 * the search runs — this record alone does not know the feature's
 * type, so {@code plan > pro} is refused by the store, which does.
 * A predicate value outside the feature's declared domain is
 * allowed and simply matches nobody: searching for a value that
 * cannot exist is a legitimate question with an empty answer, not
 * an error.
 *
 * @param feature  the feature judged
 * @param operator how the fresh observed value is compared
 * @param value    the value compared against; numbers normalize to
 *                 {@code double} when the search runs
 */
public record CohortPredicate(
        String feature, CohortOperator operator, Object value) {

    public CohortPredicate {
        Objects.requireNonNull(feature, "feature");
        Objects.requireNonNull(operator, "operator");
        Objects.requireNonNull(value, "value");
        if (feature.isBlank()) {
            throw new IllegalArgumentException(
                    "cohort predicate feature must not be blank");
        }
        feature = feature.strip();
        if (value instanceof Number number
                && !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException(
                    "cohort predicate on '" + feature
                            + "' needs a finite number, got " + value);
        }
        if (value instanceof String text && text.isBlank()) {
            throw new IllegalArgumentException(
                    "cohort predicate on '" + feature
                            + "' needs a non-blank value");
        }
    }

    /** {@code feature = value}. */
    public static CohortPredicate eq(String feature, Object value) {
        return new CohortPredicate(feature, CohortOperator.EQ, value);
    }

    /** {@code feature != value}. */
    public static CohortPredicate ne(String feature, Object value) {
        return new CohortPredicate(feature, CohortOperator.NE, value);
    }

    /** {@code feature < value} (numeric features only). */
    public static CohortPredicate lt(String feature, Object value) {
        return new CohortPredicate(feature, CohortOperator.LT, value);
    }

    /** {@code feature <= value} (numeric features only). */
    public static CohortPredicate lte(String feature, Object value) {
        return new CohortPredicate(feature, CohortOperator.LTE, value);
    }

    /** {@code feature > value} (numeric features only). */
    public static CohortPredicate gt(String feature, Object value) {
        return new CohortPredicate(feature, CohortOperator.GT, value);
    }

    /** {@code feature >= value} (numeric features only). */
    public static CohortPredicate gte(String feature, Object value) {
        return new CohortPredicate(feature, CohortOperator.GTE, value);
    }

    /** Whether a fresh observed value satisfies this predicate. */
    public boolean test(Object actual) {
        return operator.test(actual, value);
    }

    /** One-line human form: {@code spend_7d >= 30.0}. */
    public String summary() {
        return feature + " " + operator.symbol() + " " + value;
    }
}
