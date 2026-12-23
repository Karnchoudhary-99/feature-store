package com.karn.featurestore;

import java.util.List;
import java.util.Objects;

/**
 * The difference between two versions of one feature view, from the
 * consumer's side: what a model pinned to {@code fromId} gains, loses,
 * and keeps if it moves to {@code toId}.
 *
 * @param added     features only in the newer version, in its order
 * @param removed   features only in the older version, in its order
 * @param kept      features in both, in the newer version's order
 * @param reordered whether the kept features changed relative order
 * @param breaking  whether a positional consumer of the older version
 *                  would read wrong values from the newer one: anything
 *                  other than a pure append (the old feature list as a
 *                  prefix of the new one) shifts or drops slots
 */
public record FeatureViewDiff(
        String fromId, String toId,
        List<String> added, List<String> removed, List<String> kept,
        boolean reordered, boolean breaking) {

    public FeatureViewDiff {
        Objects.requireNonNull(fromId, "fromId");
        Objects.requireNonNull(toId, "toId");
        added = List.copyOf(Objects.requireNonNull(added, "added"));
        removed = List.copyOf(Objects.requireNonNull(removed, "removed"));
        kept = List.copyOf(Objects.requireNonNull(kept, "kept"));
    }

    /** Whether the two versions serve the identical feature list. */
    public boolean identical() {
        return added.isEmpty() && removed.isEmpty() && !reordered;
    }
}
