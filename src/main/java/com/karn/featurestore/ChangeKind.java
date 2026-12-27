package com.karn.featurestore;

import java.util.Locale;

/**
 * How one entry of a served vector changed between two instants —
 * the classification behind {@link FeatureChange}. The kinds are
 * judged on what serving actually returned at each instant, status
 * included, not on the raw history: a value that aged out between
 * the two reads is {@link #BECAME_DEFAULTED} even though nothing was
 * ingested, and a refresh that re-recorded the same value is
 * {@link #UNCHANGED} even though the history grew.
 *
 * <ul>
 *   <li>{@link #UNCHANGED} — fresh at both instants with the same
 *       served value. The event behind it may be newer (a same-value
 *       refresh); {@link FeatureChange#refreshed()} says so.</li>
 *   <li>{@link #VALUE_CHANGED} — fresh at both instants, different
 *       served values. For numeric features the signed delta is
 *       carried on the change.</li>
 *   <li>{@link #BECAME_OBSERVED} — a substitute (stale, missing or
 *       unavailable) at the first instant, a real value at the
 *       second: the pipeline caught up, or the entity appeared.</li>
 *   <li>{@link #BECAME_DEFAULTED} — a real value at the first
 *       instant, a substitute at the second: the value aged out, an
 *       input went stale, or a transformation broke. This is the
 *       change that silently degrades a prediction.</li>
 *   <li>{@link #STILL_DEFAULTED} — a substitute at both instants.
 *       The reason may still have changed (missing turning stale
 *       when a late value lands already aged out); the two statuses
 *       on the change name it.</li>
 * </ul>
 */
public enum ChangeKind {
    UNCHANGED,
    VALUE_CHANGED,
    BECAME_OBSERVED,
    BECAME_DEFAULTED,
    STILL_DEFAULTED;

    /**
     * True when a model would see a different entry than before: a
     * new observed value, or an entry crossing between data and
     * substitute in either direction. {@link #STILL_DEFAULTED} is
     * not a change — the model saw the same default at both ends,
     * even when the reason for it moved (missing turning stale);
     * {@link FeatureChange#statusChanged()} names that separately.
     */
    public boolean changed() {
        return this == VALUE_CHANGED || this == BECAME_OBSERVED
                || this == BECAME_DEFAULTED;
    }

    /** Lowercase wire name for JSON: {@code became_defaulted}, … */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
