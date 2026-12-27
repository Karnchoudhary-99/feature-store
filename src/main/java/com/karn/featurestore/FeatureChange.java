package com.karn.featurestore;

import java.time.Instant;
import java.util.Objects;

/**
 * How one entry of one entity's vector changed between two read
 * instants: the value and status serving returned at each, and the
 * {@link ChangeKind} that pair makes. Where
 * {@link FeatureExplanation} says why an entry held what it held at
 * one instant and {@link FeatureTimeline} lists every value an entry
 * ever held, a change answers the debugging question between two
 * predictions — "the score moved; which inputs moved, and did any
 * of them quietly become a substitute?"
 *
 * <p>Both sides are judged by the serving rules (future values
 * invisible, exactly one TTL old still fresh, a derived feature
 * inherits its inputs), so {@code beforeValue} / {@code afterValue}
 * are exactly the vector entries at the two instants, defaults
 * included. A default that happens to equal the observed value does
 * not hide the transition: fresh {@code 0} becoming the default
 * {@code 0} is {@link ChangeKind#BECAME_DEFAULTED} with
 * {@link #servedValueChanged()} false, because what the model saw
 * stopped being data even though the number did not move.
 *
 * @param feature         the feature compared
 * @param kind            the classification of the pair
 * @param beforeValue     the value served at the first instant
 * @param afterValue      the value served at the second instant
 * @param beforeStatus    why the first entry held its value
 * @param afterStatus     why the second entry held its value
 * @param beforeEventTime when the first observed value became true,
 *                        or {@code null} when nothing was observed
 *                        then (missing, or a defaulted derived entry)
 * @param afterEventTime  the same for the second instant
 * @param derived         whether the feature is derived
 * @param deprecated      whether the feature is retired; retirement
 *                        stops new data, not serving or comparing
 * @param numericDelta    {@code after - before} when both served
 *                        values are numbers and both were observed,
 *                        otherwise {@code null} — a delta against a
 *                        default would dress a substitute up as a
 *                        measurement
 */
public record FeatureChange(
        String feature,
        ChangeKind kind,
        Object beforeValue,
        Object afterValue,
        ExplanationStatus beforeStatus,
        ExplanationStatus afterStatus,
        Instant beforeEventTime,
        Instant afterEventTime,
        boolean derived,
        boolean deprecated,
        Double numericDelta) {

    public FeatureChange {
        Objects.requireNonNull(feature, "feature");
        if (feature.isBlank()) {
            throw new IllegalArgumentException("feature must not be blank");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(beforeValue, "beforeValue");
        Objects.requireNonNull(afterValue, "afterValue");
        Objects.requireNonNull(beforeStatus, "beforeStatus");
        Objects.requireNonNull(afterStatus, "afterStatus");
        boolean beforeFresh = beforeStatus == ExplanationStatus.FRESH;
        boolean afterFresh = afterStatus == ExplanationStatus.FRESH;
        ChangeKind expected = classify(beforeStatus, beforeValue,
                afterStatus, afterValue);
        if (kind != expected) {
            throw new IllegalArgumentException(
                    "change of '" + feature + "' is " + expected
                            + " (" + beforeStatus.wireName() + " "
                            + beforeValue + " -> " + afterStatus.wireName()
                            + " " + afterValue + "), not " + kind);
        }
        if (beforeFresh && beforeEventTime == null) {
            throw new IllegalArgumentException(
                    "fresh before side of '" + feature
                            + "' needs its event time");
        }
        if (afterFresh && afterEventTime == null) {
            throw new IllegalArgumentException(
                    "fresh after side of '" + feature
                            + "' needs its event time");
        }
        if (numericDelta != null) {
            if (!beforeFresh || !afterFresh
                    || !(beforeValue instanceof Number)
                    || !(afterValue instanceof Number)) {
                throw new IllegalArgumentException(
                        "numeric delta of '" + feature
                                + "' needs two observed numbers, got "
                                + beforeStatus.wireName() + " " + beforeValue
                                + " -> " + afterStatus.wireName() + " "
                                + afterValue);
            }
            double delta = ((Number) afterValue).doubleValue()
                    - ((Number) beforeValue).doubleValue();
            if (Double.compare(numericDelta, delta) != 0) {
                throw new IllegalArgumentException(
                        "numeric delta of '" + feature + "' is " + delta
                                + ", not " + numericDelta);
            }
        }
    }

    /** The one classification rule, shared by store and validation. */
    static ChangeKind classify(ExplanationStatus beforeStatus,
            Object beforeValue, ExplanationStatus afterStatus,
            Object afterValue) {
        boolean beforeFresh = beforeStatus == ExplanationStatus.FRESH;
        boolean afterFresh = afterStatus == ExplanationStatus.FRESH;
        if (beforeFresh && afterFresh) {
            return Objects.equals(beforeValue, afterValue)
                    ? ChangeKind.UNCHANGED : ChangeKind.VALUE_CHANGED;
        }
        if (beforeFresh) {
            return ChangeKind.BECAME_DEFAULTED;
        }
        if (afterFresh) {
            return ChangeKind.BECAME_OBSERVED;
        }
        return ChangeKind.STILL_DEFAULTED;
    }

    /** Builds the change between two explanations of one feature. */
    static FeatureChange between(FeatureExplanation before,
            FeatureExplanation after) {
        if (!before.feature().equals(after.feature())) {
            throw new IllegalArgumentException(
                    "cannot diff '" + before.feature() + "' against '"
                            + after.feature() + "'");
        }
        Double delta = null;
        if (!before.defaulted() && !after.defaulted()
                && before.value() instanceof Number beforeNumber
                && after.value() instanceof Number afterNumber) {
            delta = afterNumber.doubleValue() - beforeNumber.doubleValue();
        }
        return new FeatureChange(
                before.feature(),
                classify(before.status(), before.value(),
                        after.status(), after.value()),
                before.value(), after.value(),
                before.status(), after.status(),
                before.eventTime(), after.eventTime(),
                before.derived(), before.deprecated() || after.deprecated(),
                delta);
    }

    /** True when the served value itself differs, default or not. */
    public boolean servedValueChanged() {
        return !Objects.equals(beforeValue, afterValue);
    }

    /** True when the reason for the entry changed, value or not. */
    public boolean statusChanged() {
        return beforeStatus != afterStatus;
    }

    /**
     * True when the entry is unchanged in value but backed by a
     * newer event — a same-value refresh that extended its life.
     */
    public boolean refreshed() {
        return kind == ChangeKind.UNCHANGED
                && beforeEventTime != null && afterEventTime != null
                && afterEventTime.isAfter(beforeEventTime);
    }

    /** One line: {@code txn_count_7d: became_defaulted 12 -> 0 (fresh -> stale)}. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append(feature).append(": ").append(kind.wireName())
                .append(' ').append(beforeValue)
                .append(" -> ").append(afterValue)
                .append(" (").append(beforeStatus.wireName())
                .append(" -> ").append(afterStatus.wireName()).append(')');
        if (numericDelta != null && numericDelta != 0.0) {
            out.append(" delta ").append(numericDelta > 0 ? "+" : "")
                    .append(trimmed(numericDelta));
        }
        if (refreshed()) {
            out.append(" refreshed at ").append(afterEventTime);
        }
        return out.toString();
    }

    private static String trimmed(double value) {
        return value == Math.rint(value)
                ? Long.toString((long) value) : Double.toString(value);
    }
}
