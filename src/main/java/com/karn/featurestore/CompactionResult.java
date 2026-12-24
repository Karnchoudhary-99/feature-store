package com.karn.featurestore;

import java.time.Instant;
import java.util.Objects;

/**
 * What a retention compaction removed and kept. {@code featureName}
 * is {@code null} when the whole store was compacted, or the one
 * feature in scope. {@code valuesKept} counts every value still
 * stored in scope afterwards, so {@code valuesRemoved + valuesKept}
 * is the in-scope total before the run. {@code anchorsKept} counts
 * histories where compaction dropped older values but retained the
 * newest pre-cutoff value — the anchor that keeps point-in-time
 * reads at or after the cutoff exactly as they were.
 */
public record CompactionResult(
        Instant cutoff,
        String featureName,
        int valuesRemoved,
        int valuesKept,
        int historiesCompacted,
        int entitiesAffected,
        int anchorsKept) {

    public CompactionResult {
        Objects.requireNonNull(cutoff, "cutoff");
        if (valuesRemoved < 0 || valuesKept < 0 || historiesCompacted < 0
                || entitiesAffected < 0 || anchorsKept < 0) {
            throw new IllegalArgumentException("compaction counts must not be negative");
        }
        if (anchorsKept > historiesCompacted) {
            throw new IllegalArgumentException(
                    "anchors kept cannot exceed histories compacted");
        }
    }

    /** Whether anything was actually dropped. */
    public boolean compactedAnything() {
        return valuesRemoved > 0;
    }

    /** One line for logs and demos. */
    public String summary() {
        return "compacted before " + cutoff
                + (featureName == null ? "" : " feature '" + featureName + "'")
                + ": removed " + valuesRemoved + " value(s) from "
                + historiesCompacted + " histor"
                + (historiesCompacted == 1 ? "y" : "ies")
                + " across " + entitiesAffected + " entit"
                + (entitiesAffected == 1 ? "y" : "ies")
                + ", kept " + valuesKept + " (" + anchorsKept + " anchor(s))";
    }
}
