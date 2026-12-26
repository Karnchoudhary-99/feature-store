package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Why one entry of a vector served at one instant holds the value it
 * holds — the per-entity, per-feature answer behind the vector's
 * defaulted names. A model (or the human debugging it at 3am) can
 * tell a real value from a substitute, and a substitute's cause from
 * its fix: a stale entry names the event that aged out and when,
 * a missing entry says whether anything was ever recorded, and a
 * derived entry carries the explanation of every input, recursively,
 * so the culprit input is named instead of guessed.
 *
 * @param feature       the feature explained
 * @param status        fresh, or which kind of substitute was served
 * @param value         the value actually served — the observed value
 *                      when fresh, the declared default otherwise;
 *                      always identical to the vector entry
 * @param observedValue the real value behind the entry when one
 *                      exists: the stored value for a raw feature
 *                      (fresh or stale), the computed value for a
 *                      fresh derived feature; {@code null} when
 *                      missing, and for a derived feature that
 *                      defaulted, because computing one from
 *                      substitutes would fabricate it
 * @param defaultValue  the declared default, served whenever the
 *                      status is not fresh
 * @param derived       whether the feature is derived (computed from
 *                      inputs) rather than ingested
 * @param deprecated    whether the feature is retired; deprecation
 *                      stops new dependence, not serving, so a
 *                      deprecated feature still explains as fresh
 *                      when its history is fresh — the flag is here
 *                      so the reader knows not to build on it
 * @param eventTime     when the observed value became true: the
 *                      stored event for a raw feature, the newest
 *                      input's event for a fresh derived feature
 *                      (the same timestamp {@code asOf} reports);
 *                      {@code null} when nothing was observed
 * @param age           read instant minus {@code eventTime};
 *                      {@code null} exactly when {@code eventTime} is
 * @param ttl           the declared TTL for a raw feature
 *                      ({@code null} means it never goes stale);
 *                      always {@code null} for a derived feature,
 *                      whose freshness is inherited from its inputs
 * @param expiresAt     when the entry stops (or stopped) being
 *                      fresh: {@code eventTime + ttl} for a raw
 *                      feature, the earliest input expiry for a
 *                      derived feature whose inputs all exist;
 *                      {@code null} when nothing expires or an input
 *                      is missing. A value exactly at its expiry is
 *                      still fresh — staleness starts after it
 * @param nextEventTime for a raw feature with no value at or before
 *                      the read instant, the first recorded event
 *                      after it — proof the value exists but is in
 *                      the future and stays invisible to the
 *                      point-in-time read (its value is never
 *                      shown); {@code null} otherwise
 * @param detail        one human sentence naming the cause
 * @param inputs        for a derived feature, the explanation of
 *                      every input in declaration order; empty for a
 *                      raw feature
 */
public record FeatureExplanation(
        String feature,
        ExplanationStatus status,
        Object value,
        Object observedValue,
        Object defaultValue,
        boolean derived,
        boolean deprecated,
        Instant eventTime,
        Duration age,
        Duration ttl,
        Instant expiresAt,
        Instant nextEventTime,
        String detail,
        List<FeatureExplanation> inputs) {

    public FeatureExplanation {
        Objects.requireNonNull(feature, "feature");
        if (feature.isBlank()) {
            throw new IllegalArgumentException("feature must not be blank");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(defaultValue, "defaultValue");
        Objects.requireNonNull(detail, "detail");
        if (detail.isBlank()) {
            throw new IllegalArgumentException(
                    "explanation of '" + feature + "' needs a detail sentence");
        }
        Objects.requireNonNull(inputs, "inputs");
        inputs = List.copyOf(inputs);
        if (!derived && !inputs.isEmpty()) {
            throw new IllegalArgumentException(
                    "raw feature '" + feature + "' cannot explain inputs");
        }
        if ((eventTime == null) != (age == null)) {
            throw new IllegalArgumentException(
                    "explanation of '" + feature + "': age is set exactly "
                            + "when eventTime is");
        }
        if (age != null && age.isNegative()) {
            throw new IllegalArgumentException(
                    "explanation of '" + feature + "': age must not be "
                            + "negative, got " + age);
        }
        if (status == ExplanationStatus.FRESH
                && (observedValue == null || eventTime == null)) {
            throw new IllegalArgumentException(
                    "fresh explanation of '" + feature + "' needs the "
                            + "observed value and its event time");
        }
        if (status == ExplanationStatus.MISSING && observedValue != null) {
            throw new IllegalArgumentException(
                    "missing explanation of '" + feature + "' cannot carry "
                            + "an observed value");
        }
        if (!derived && status == ExplanationStatus.UNAVAILABLE) {
            throw new IllegalArgumentException(
                    "raw feature '" + feature + "' is never unavailable: a "
                            + "stored value was validated at ingest");
        }
    }

    /** True when the declared default was served instead of a value. */
    public boolean defaulted() {
        return status.defaulted();
    }

    /** The inputs that kept a derived feature from being fresh. */
    public List<FeatureExplanation> blockingInputs() {
        return inputs.stream().filter(FeatureExplanation::defaulted).toList();
    }

    /** One line: {@code txn_count_7d: stale — <detail>}. */
    public String summary() {
        return feature + ": " + status.wireName() + " — " + detail;
    }
}
