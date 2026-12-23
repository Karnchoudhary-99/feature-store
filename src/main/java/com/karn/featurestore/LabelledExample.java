package com.karn.featurestore;

import java.time.Instant;
import java.util.Objects;

/**
 * One labelled observation to join features onto: an entity, the instant
 * the label was observed, and the label itself.
 *
 * <p>The event time is the leakage boundary. When a training set is
 * built, every feature for this example is read as of {@code eventTime}
 * — values that only became true afterwards are never visible, however
 * much later the export runs.
 *
 * @param entityId  the entity the label belongs to; must not be blank
 * @param eventTime when the label was observed
 * @param label     the target value: a finite number, a boolean, or a
 *                  string (classification / regression / binary alike)
 */
public record LabelledExample(String entityId, Instant eventTime, Object label) {

    public LabelledExample {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(eventTime, "eventTime");
        Objects.requireNonNull(label, "label");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        if (label instanceof Number number && !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException("label must be finite, got " + label);
        }
        if (!(label instanceof Number) && !(label instanceof Boolean)
                && !(label instanceof String)) {
            throw new IllegalArgumentException(
                    "label must be a number, boolean, or string, got "
                            + label.getClass().getSimpleName());
        }
    }
}
