package com.karn.featurestore;

import java.time.Instant;
import java.util.Objects;

/** A stored feature value and the instant it became true (event time). */
public record FeatureValue(Object value, Instant eventTime) {

    public FeatureValue {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(eventTime, "eventTime");
    }
}
