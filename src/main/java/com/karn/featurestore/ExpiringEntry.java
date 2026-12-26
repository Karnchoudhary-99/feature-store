package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * One entity's currently-fresh feature value that will stop being
 * fresh inside a forecast horizon if nothing new is ingested — the
 * row an operator acts on before the pipeline gap becomes a serving
 * default instead of after.
 *
 * <p>The expiry is judged exactly as serving judges it: a value
 * exactly one TTL old is still fresh, so {@code expiresAt} is the
 * last instant the value serves and staleness starts after it. For a
 * derived feature the expiry is inherited from its inputs, and
 * {@code limitingFeature} names the raw input whose expiry is the
 * earliest — the input to refresh first. For a raw feature the
 * limiting feature is the feature itself.
 *
 * @param entityId        the entity whose value is expiring
 * @param feature         the feature that will go stale
 * @param derived         whether the feature is computed from inputs
 * @param limitingFeature the raw feature whose TTL decides the
 *                        expiry (the feature itself when raw)
 * @param eventTime       when the limiting value was recorded
 * @param expiresAt       the last instant the value is still fresh
 * @param remaining       {@code expiresAt} minus the forecast
 *                        instant; never negative, because an entry
 *                        is only listed while it is still fresh
 */
public record ExpiringEntry(
        String entityId,
        String feature,
        boolean derived,
        String limitingFeature,
        Instant eventTime,
        Instant expiresAt,
        Duration remaining) {

    public ExpiringEntry {
        Objects.requireNonNull(entityId, "entityId");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        Objects.requireNonNull(feature, "feature");
        if (feature.isBlank()) {
            throw new IllegalArgumentException("feature must not be blank");
        }
        Objects.requireNonNull(limitingFeature, "limitingFeature");
        if (limitingFeature.isBlank()) {
            throw new IllegalArgumentException(
                    "limitingFeature must not be blank for '" + feature + "'");
        }
        if (!derived && !limitingFeature.equals(feature)) {
            throw new IllegalArgumentException(
                    "raw feature '" + feature + "' is limited by itself, not '"
                            + limitingFeature + "'");
        }
        Objects.requireNonNull(eventTime, "eventTime");
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (expiresAt.isBefore(eventTime)) {
            throw new IllegalArgumentException(
                    "expiry of '" + feature + "' for '" + entityId
                            + "' is before its event time");
        }
        Objects.requireNonNull(remaining, "remaining");
        if (remaining.isNegative()) {
            throw new IllegalArgumentException(
                    "remaining time for '" + feature + "' of '" + entityId
                            + "' must not be negative, got " + remaining);
        }
    }

    /** One line for logs: who, what, and the last fresh instant. */
    public String summary() {
        return entityId + " " + feature + " expires at " + expiresAt
                + " (in " + remaining + ")"
                + (derived ? " limited by " + limitingFeature : "");
    }
}
