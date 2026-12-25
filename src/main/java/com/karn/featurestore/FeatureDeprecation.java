package com.karn.featurestore;

import java.time.Instant;
import java.util.Objects;

/**
 * A feature's retirement notice: which feature, why, what to use
 * instead (if anything), and when the decision was made.
 *
 * <p>Deprecation is a lifecycle state, not a deletion. The
 * definition and its history stay exactly as they were, so a model
 * pinned to an old view version keeps serving and training rows
 * keep reproducing; what stops is new dependence — no new values
 * are ingested, and no new view version or derived feature may
 * build on a deprecated feature. The reason is required because
 * "deprecated" without a why leaves the next team guessing whether
 * the feature is wrong, superseded, or merely unfashionable, and
 * the replacement is named so consumers have somewhere to go.
 *
 * <p>{@code replacement} is {@code null} when there is none — a
 * feature being retired outright rather than superseded. It may
 * not be the feature itself. Whether the replacement exists and
 * is itself still active is checked by {@link FeatureStore} when
 * the deprecation is recorded, since only the store knows the
 * registry.
 */
public record FeatureDeprecation(
        String feature, String reason, String replacement, Instant deprecatedAt) {

    public FeatureDeprecation {
        Objects.requireNonNull(feature, "feature");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(deprecatedAt, "deprecatedAt");
        if (feature.isBlank()) {
            throw new IllegalArgumentException("deprecated feature name must not be blank");
        }
        reason = reason.strip();
        if (reason.isEmpty()) {
            throw new IllegalArgumentException(
                    "deprecating '" + feature + "' needs a reason; a bare 'deprecated'"
                            + " leaves consumers guessing why");
        }
        if (replacement != null) {
            if (replacement.isBlank()) {
                throw new IllegalArgumentException(
                        "replacement for '" + feature + "' must not be blank;"
                                + " use null when there is no replacement");
            }
            if (replacement.equals(feature)) {
                throw new IllegalArgumentException(
                        "feature '" + feature + "' cannot be its own replacement");
            }
        }
    }

    /** Whether a successor feature is named. */
    public boolean hasReplacement() {
        return replacement != null;
    }

    /** One line for logs and demos. */
    public String summary() {
        return feature + " deprecated at " + deprecatedAt + ": " + reason
                + (replacement == null
                        ? " (no replacement)"
                        : " (use '" + replacement + "' instead)");
    }
}
