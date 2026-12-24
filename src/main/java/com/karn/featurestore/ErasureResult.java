package com.karn.featurestore;

import java.util.List;
import java.util.Objects;

/**
 * What an erasure removed. {@code featureName} is {@code null} when
 * the whole entity was erased, or the one feature whose history was
 * erased. {@code existed} is false when there was nothing to erase —
 * erasure is idempotent, so repeating a right-to-be-forgotten request
 * (or erasing an entity the store never saw) succeeds and reports
 * that nothing was there, instead of failing a retry.
 */
public record ErasureResult(
        String entityId,
        String featureName,
        boolean existed,
        int valuesRemoved,
        List<String> featuresAffected) {

    public ErasureResult {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(featuresAffected, "featuresAffected");
        if (valuesRemoved < 0) {
            throw new IllegalArgumentException("valuesRemoved must not be negative");
        }
        if (!existed && (valuesRemoved != 0 || !featuresAffected.isEmpty())) {
            throw new IllegalArgumentException(
                    "an erasure that found nothing cannot report removals");
        }
        featuresAffected = List.copyOf(featuresAffected);
    }

    /** One line for logs and demos. */
    public String summary() {
        if (!existed) {
            return "nothing to erase for entity '" + entityId + "'"
                    + (featureName == null ? "" : " feature '" + featureName + "'");
        }
        return "erased " + valuesRemoved + " value(s) for entity '" + entityId + "'"
                + (featureName == null
                        ? " across " + featuresAffected
                        : " feature '" + featureName + "'");
    }
}
