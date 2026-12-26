package com.karn.featurestore;

import java.util.Objects;

/**
 * One entity's row in a batch-scoring run: the entity and the vector
 * assembled for it at the run's instant, through the same assembly
 * path as single-entity serving — a batch row and a served vector
 * for the same entity at the same instant cannot disagree.
 */
public record BatchScoreRow(String entityId, FeatureVector features) {

    public BatchScoreRow {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(features, "features");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entity id must not be blank");
        }
    }

    /** True when every entry is a real served value, none defaulted. */
    public boolean fullyObserved() {
        return features.defaulted().isEmpty();
    }
}
