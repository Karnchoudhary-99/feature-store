package com.karn.featurestore;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * How available one feature was across every known entity over a
 * window: freshness integrated over time instead of sampled at one
 * instant. A pipeline that was down for two days and recovered
 * before the freshness check looks perfect in a snapshot and shows
 * up here as the outage it was.
 *
 * <p>Durations are summed over entities, so {@code fresh + stale +
 * missing + unavailable} is exactly {@code entities × window} and
 * {@link #availabilityRate()} is the share of entity-time serving
 * would have served a real value. Per-entity rows are worst first
 * (lowest availability, then entity id) so the entities a fix
 * should start with lead the list.
 *
 * @param featureName     the feature this row describes
 * @param derived         whether it is computed from inputs
 * @param entities        known entities judged
 * @param window          length of the window judged
 * @param fresh           entity-time serving would serve a real value
 * @param stale           entity-time a present value was past its TTL
 * @param missing         entity-time no value existed yet
 * @param unavailable     entity-time a derived transformation failed
 * @param gaps            outage gaps summed over entities
 * @param longestGap      worst single gap, zero when fully covered
 * @param fullyCovered    entities fresh for the whole window
 * @param neverFresh      entities never fresh in the window
 * @param entityRows      one row per entity, worst first
 */
public record FeatureAvailability(
        String featureName,
        boolean derived,
        int entities,
        Duration window,
        Duration fresh,
        Duration stale,
        Duration missing,
        Duration unavailable,
        int gaps,
        Duration longestGap,
        int fullyCovered,
        int neverFresh,
        List<EntityAvailability> entityRows) {

    public FeatureAvailability {
        Objects.requireNonNull(featureName, "featureName");
        if (featureName.isBlank()) {
            throw new IllegalArgumentException("featureName must not be blank");
        }
        Objects.requireNonNull(window, "window");
        Objects.requireNonNull(fresh, "fresh");
        Objects.requireNonNull(stale, "stale");
        Objects.requireNonNull(missing, "missing");
        Objects.requireNonNull(unavailable, "unavailable");
        Objects.requireNonNull(longestGap, "longestGap");
        Objects.requireNonNull(entityRows, "entityRows");
        if (entities < 0 || gaps < 0 || fullyCovered < 0 || neverFresh < 0
                || fullyCovered > entities || neverFresh > entities) {
            throw new IllegalArgumentException(
                    "availability counts for '" + featureName + "' are inconsistent");
        }
        if (entityRows.size() != entities) {
            throw new IllegalArgumentException(
                    "availability rows for '" + featureName + "' number "
                            + entityRows.size() + ", not the " + entities
                            + " entities judged");
        }
        entityRows = List.copyOf(entityRows);
        Duration freshSum = Duration.ZERO;
        Duration staleSum = Duration.ZERO;
        Duration missingSum = Duration.ZERO;
        Duration unavailableSum = Duration.ZERO;
        int gapSum = 0;
        int covered = 0;
        int never = 0;
        Duration worst = Duration.ZERO;
        for (EntityAvailability row : entityRows) {
            if (!row.window().equals(window)) {
                throw new IllegalArgumentException(
                        "availability row for '" + row.entityId() + "' judged window "
                                + row.window() + ", not " + window);
            }
            freshSum = freshSum.plus(row.fresh());
            staleSum = staleSum.plus(row.stale());
            missingSum = missingSum.plus(row.missing());
            unavailableSum = unavailableSum.plus(row.unavailable());
            gapSum += row.gaps();
            covered += row.fullyCovered() ? 1 : 0;
            never += row.neverFresh() ? 1 : 0;
            if (row.longestGap().compareTo(worst) > 0) {
                worst = row.longestGap();
            }
        }
        if (!freshSum.equals(fresh) || !staleSum.equals(stale)
                || !missingSum.equals(missing)
                || !unavailableSum.equals(unavailable)
                || gapSum != gaps || covered != fullyCovered
                || never != neverFresh || !worst.equals(longestGap)) {
            throw new IllegalArgumentException(
                    "availability roll-up for '" + featureName
                            + "' disagrees with its entity rows");
        }
    }

    /** Entity-time serving would substitute the default. */
    public Duration defaulted() {
        return stale.plus(missing).plus(unavailable);
    }

    /**
     * Share of entity-time serving would serve a real value, 0–1.
     * Zero when there are no entities — no coverage is not full
     * coverage, and an alert threshold should trip on it.
     */
    public double availabilityRate() {
        return entities == 0 ? 0.0
                : (double) fresh.toNanos()
                        / ((double) window.toNanos() * entities);
    }

    /** Share of entity-time a value existed, fresh or stale. */
    public double presentRate() {
        return entities == 0 ? 0.0
                : (double) fresh.plus(stale).toNanos()
                        / ((double) window.toNanos() * entities);
    }

    /** Every entity fresh for the whole window. False with no entities. */
    public boolean fullyAvailable() {
        return entities > 0 && fullyCovered == entities;
    }

    /** One line for logs and dashboards. */
    public String summary() {
        return featureName + ": availability "
                + Math.round(availabilityRate() * 100) + "% over " + window
                + " (" + entities + " entities, " + gaps + " gap(s)"
                + (longestGap.isZero() ? "" : ", longest " + longestGap)
                + ", fully covered " + fullyCovered
                + ", never fresh " + neverFresh + ")";
    }
}
