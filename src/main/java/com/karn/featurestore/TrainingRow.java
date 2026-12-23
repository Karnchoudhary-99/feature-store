package com.karn.featurestore;

import java.time.Instant;
import java.util.Objects;

/**
 * One row of a built training set: the labelled example it came from,
 * joined to the feature vector that was true at the label's event time.
 * Entries the store had to default (missing or stale at that instant)
 * stay named in {@code features.defaulted()} — a training row should
 * never silently pretend a substitute was a real observation.
 */
public record TrainingRow(
        String entityId, Instant eventTime, Object label, FeatureVector features) {

    public TrainingRow {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(eventTime, "eventTime");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(features, "features");
    }
}
