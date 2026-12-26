package com.karn.featurestore;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * How one feature's freshness will decay over a forecast horizon if
 * nothing new is ingested: how many entities are fresh now, how many
 * of those stop being fresh before the horizon ends, and which ones
 * they are, soonest first.
 *
 * <p>This is the forward-looking twin of {@link FeatureFreshness}.
 * Freshness says where serving already substitutes defaults; this
 * says where it is about to, while there is still time to fix the
 * pipeline. The horizon is half-open, like the distribution window:
 * an entry expiring exactly at the horizon end is still fresh at
 * that instant (exactly one TTL old is fresh) and is not counted,
 * so {@link #projectedFresh()} is exactly the fresh count a
 * freshness report at the horizon end would show, assuming no new
 * ingestion and no future-dated values becoming visible.
 *
 * <p>Entities already defaulted (stale, missing or unavailable) are
 * counted but never listed as expiring — they have nothing left to
 * lose. A fresh value with no TTL (or, for a derived feature, no
 * input with a TTL) never expires and is counted apart, so a
 * feature can be fully fresh and still have nothing at risk.
 *
 * @param featureName  the feature this row describes
 * @param derived      whether it is computed from inputs
 * @param entities     known entities judged (the freshness
 *                     population: every entity with any value)
 * @param fresh        entities serving would serve a real value now
 * @param expiring     fresh entities whose value stops being fresh
 *                     before the horizon end
 * @param neverExpires fresh entities with no expiry at all
 * @param defaulted    entities already stale, missing or
 *                     unavailable at the forecast instant
 * @param entries      the expiring entities, soonest expiry first
 *                     (entity id breaks ties), one per expiring
 *                     entity
 */
public record FeatureExpiry(
        String featureName,
        boolean derived,
        int entities,
        int fresh,
        int expiring,
        int neverExpires,
        int defaulted,
        List<ExpiringEntry> entries) {

    public FeatureExpiry {
        Objects.requireNonNull(featureName, "featureName");
        if (featureName.isBlank()) {
            throw new IllegalArgumentException("featureName must not be blank");
        }
        if (entities < 0 || fresh < 0 || expiring < 0
                || neverExpires < 0 || defaulted < 0) {
            throw new IllegalArgumentException(
                    "expiry counts must not be negative for '" + featureName + "'");
        }
        if (fresh + defaulted != entities) {
            throw new IllegalArgumentException(
                    "expiry buckets for '" + featureName + "' sum to "
                            + (fresh + defaulted) + ", not the " + entities
                            + " entities judged");
        }
        if (expiring > fresh || neverExpires > fresh
                || expiring + neverExpires > fresh) {
            throw new IllegalArgumentException(
                    "expiring (" + expiring + ") and never-expiring ("
                            + neverExpires + ") entities of '" + featureName
                            + "' cannot exceed its " + fresh + " fresh entities");
        }
        Objects.requireNonNull(entries, "entries");
        entries = List.copyOf(entries);
        if (entries.size() != expiring) {
            throw new IllegalArgumentException(
                    "expiring entries for '" + featureName + "' number "
                            + entries.size() + ", not the " + expiring + " counted");
        }
        for (int i = 0; i < entries.size(); i++) {
            ExpiringEntry entry = entries.get(i);
            if (!entry.feature().equals(featureName)) {
                throw new IllegalArgumentException(
                        "expiring entry for '" + entry.feature()
                                + "' does not belong to '" + featureName + "'");
            }
            if (i > 0) {
                ExpiringEntry previous = entries.get(i - 1);
                int order = previous.expiresAt().compareTo(entry.expiresAt());
                if (order > 0 || (order == 0
                        && previous.entityId().compareTo(entry.entityId()) >= 0)) {
                    throw new IllegalArgumentException(
                            "expiring entries for '" + featureName
                                    + "' must be soonest first, entity id "
                                    + "breaking ties, without duplicates");
                }
            }
        }
    }

    /** Fresh entities still fresh at the horizon end, no new data. */
    public int projectedFresh() {
        return fresh - expiring;
    }

    /** Fraction of entities fresh now, 0 when there are none. */
    public double freshRate() {
        return entities == 0 ? 0.0 : (double) fresh / entities;
    }

    /**
     * Fraction of entities still fresh at the horizon end if nothing
     * is ingested. Zero with no entities — no coverage projected is
     * not full coverage, and an alert threshold should trip on it.
     */
    public double projectedFreshRate() {
        return entities == 0 ? 0.0 : (double) projectedFresh() / entities;
    }

    /** Share of currently-fresh entities that expire in the horizon. */
    public double expiringShareOfFresh() {
        return fresh == 0 ? 0.0 : (double) expiring / fresh;
    }

    /** Whether any fresh entity goes stale inside the horizon. */
    public boolean atRisk() {
        return expiring > 0;
    }

    /** The soonest expiry in the horizon, if any entity expires. */
    public Optional<Instant> earliestExpiry() {
        return entries.isEmpty()
                ? Optional.empty()
                : Optional.of(entries.get(0).expiresAt());
    }

    /** The latest expiry inside the horizon, if any entity expires. */
    public Optional<Instant> latestExpiry() {
        return entries.isEmpty()
                ? Optional.empty()
                : Optional.of(entries.get(entries.size() - 1).expiresAt());
    }

    /** One line for logs and dashboards. */
    public String summary() {
        return featureName + ": fresh=" + fresh + "/" + entities
                + " expiring=" + expiring
                + " projected=" + projectedFresh() + "/" + entities
                + " (" + Math.round(projectedFreshRate() * 100) + "%)"
                + earliestExpiry()
                        .map(at -> " earliest=" + at).orElse("");
    }
}
