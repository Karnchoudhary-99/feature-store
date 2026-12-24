package com.karn.featurestore;

/**
 * What a snapshot holds: raw feature definitions, derived feature
 * definitions, published view versions, ingested values, and the
 * entities those values belong to. Written into the snapshot's
 * closing line and verified on load, so a truncated or hand-edited
 * file is caught instead of silently restoring half a store.
 */
public record SnapshotStats(int features, int derived, int views, int values, int entities) {

    public SnapshotStats {
        if (features < 0 || derived < 0 || views < 0 || values < 0 || entities < 0) {
            throw new IllegalArgumentException("snapshot counts must not be negative");
        }
    }
}
