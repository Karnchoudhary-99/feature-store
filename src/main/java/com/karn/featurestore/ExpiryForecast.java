package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An expiry forecast over a set of features: from one instant, over
 * one horizon, which currently-fresh values stop being fresh if
 * nothing new is ingested — one {@link FeatureExpiry} row per
 * feature, in the order requested (registration order for the whole
 * store, view order for a pinned view), plus the roll-ups an
 * operator alerts on before the defaults start.
 *
 * <p>The forecast is point-in-time like everything else in the
 * store: it judges the values visible at {@link #at()}, so a
 * future-dated value does not rescue an expiring entry in the
 * forecast even though it will when its time comes. That is the
 * honest reading of "what happens if the pipeline stays stopped":
 * the answer must not be flattered by data that has not landed.
 *
 * @param at       the instant judged
 * @param horizon  how far ahead to look; never negative. The window
 *                 is {@code [at, at + horizon)} for expiries — an
 *                 entry expiring exactly at the end is still fresh
 *                 then and is not counted
 * @param viewId   pinned view id ({@code churn@v1}) when the
 *                 forecast covers exactly one view version, else
 *                 {@code ""}
 * @param entities known entities judged (the same for every row)
 * @param features one row per feature, in request order
 */
public record ExpiryForecast(
        Instant at,
        Duration horizon,
        String viewId,
        int entities,
        List<FeatureExpiry> features) {

    public ExpiryForecast {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(horizon, "horizon");
        if (horizon.isNegative()) {
            throw new IllegalArgumentException(
                    "horizon must not be negative, got " + horizon);
        }
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(features, "features");
        if (entities < 0) {
            throw new IllegalArgumentException("entities must not be negative");
        }
        features = List.copyOf(features);
        for (FeatureExpiry row : features) {
            if (row.entities() != entities) {
                throw new IllegalArgumentException(
                        "expiry row for '" + row.featureName() + "' judged "
                                + row.entities() + " entities, not the "
                                + "forecast's " + entities);
            }
        }
        long distinct = features.stream()
                .map(FeatureExpiry::featureName).distinct().count();
        if (distinct != features.size()) {
            throw new IllegalArgumentException(
                    "expiry forecast names a feature twice");
        }
    }

    /** The instant the horizon ends; expiries at it are not counted. */
    public Instant horizonEnd() {
        return at.plus(horizon);
    }

    /** The row for one feature, if the forecast covers it. */
    public Optional<FeatureExpiry> feature(String featureName) {
        return features.stream()
                .filter(row -> row.featureName().equals(featureName))
                .findFirst();
    }

    /** Feature names covered, in forecast order. */
    public List<String> featureNames() {
        return features.stream().map(FeatureExpiry::featureName).toList();
    }

    /** Expiring (entity, feature) pairs across every covered feature. */
    public int totalExpiring() {
        return features.stream().mapToInt(FeatureExpiry::expiring).sum();
    }

    /** Features with at least one expiring entity, soonest first. */
    public List<FeatureExpiry> atRisk() {
        return features.stream()
                .filter(FeatureExpiry::atRisk)
                .sorted(Comparator
                        .comparing((FeatureExpiry row) ->
                                row.earliestExpiry().orElseThrow())
                        .thenComparing(FeatureExpiry::featureName))
                .toList();
    }

    /**
     * Every expiring entry across the covered features, soonest
     * first (feature, then entity, break ties) — the work list in
     * the order the defaults would start.
     */
    public List<ExpiringEntry> soonestEntries() {
        return features.stream()
                .flatMap(row -> row.entries().stream())
                .sorted(Comparator.comparing(ExpiringEntry::expiresAt)
                        .thenComparing(ExpiringEntry::feature)
                        .thenComparing(ExpiringEntry::entityId))
                .toList();
    }

    /** The soonest expiry anywhere in the forecast, if any. */
    public Optional<Instant> earliestExpiry() {
        return soonestEntries().stream()
                .map(ExpiringEntry::expiresAt).findFirst();
    }

    /**
     * Rows whose projected fresh rate at the horizon end is below
     * {@code minProjectedFreshRate} (0–1), worst first — the alert
     * list to page on while there is still time to act. A feature
     * exactly at the threshold is not alerting; an empty store
     * alerts on everything above a zero threshold, because no
     * coverage projected is not coverage.
     */
    public List<FeatureExpiry> alerts(double minProjectedFreshRate) {
        if (Double.isNaN(minProjectedFreshRate)
                || minProjectedFreshRate < 0.0
                || minProjectedFreshRate > 1.0) {
            throw new IllegalArgumentException(
                    "minProjectedFreshRate must be between 0 and 1, got "
                            + minProjectedFreshRate);
        }
        return features.stream()
                .filter(row -> row.projectedFreshRate() < minProjectedFreshRate)
                .sorted(Comparator
                        .comparingDouble(FeatureExpiry::projectedFreshRate)
                        .thenComparing(FeatureExpiry::featureName))
                .toList();
    }

    /** Whether every covered feature stays at or above the threshold. */
    public boolean healthy(double minProjectedFreshRate) {
        return alerts(minProjectedFreshRate).isEmpty();
    }

    /** Mean projected fresh rate; 0 when no feature is covered. */
    public double meanProjectedFreshRate() {
        return features.isEmpty()
                ? 0.0
                : features.stream()
                        .mapToDouble(FeatureExpiry::projectedFreshRate)
                        .average().orElse(0.0);
    }

    /** One line for logs, then one line per feature, at-risk first. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("expiry forecast at ").append(at)
                .append(" over ").append(horizon)
                .append(viewId.isEmpty() ? "" : " for " + viewId)
                .append(": ").append(features.size()).append(" features, ")
                .append(entities).append(" entities, ")
                .append(totalExpiring()).append(" expiring, mean projected fresh ")
                .append(Math.round(meanProjectedFreshRate() * 100)).append('%');
        List<FeatureExpiry> ordered = new java.util.ArrayList<>(atRisk());
        features.stream().filter(row -> !row.atRisk()).forEach(ordered::add);
        for (FeatureExpiry row : ordered) {
            out.append('\n').append("  ").append(row.summary());
        }
        return out.toString();
    }
}
