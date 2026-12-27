package com.karn.featurestore;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Every numeric pair among a set of features, correlated across
 * entities at one instant — the redundancy scan for a whole view:
 * which of the features a model pins are carrying each other's
 * signal, and which pairs cannot be judged yet because too few
 * entities are fresh on both.
 *
 * <p>Only numeric features can correlate. Non-numeric features in
 * the scope (a view naturally mixes plans and flags with counts)
 * are named in {@code skippedFeatures} rather than silently
 * dropped, so the report never reads as if it judged them.
 * {@code featureNames} is the numeric set actually paired, in
 * scope order; {@code pairs} is strongest first by
 * {@code |pearson|} with undefined pairs last, so the redundancy
 * candidates lead and the unjudgeable pairs are still present,
 * named by their status.
 *
 * @param at              the instant judged, point-in-time
 * @param viewId          pinned view id ({@code churn@v2}), or
 *                        empty for an ad-hoc / whole-store scope
 * @param featureNames    numeric features paired, in scope order
 * @param skippedFeatures non-numeric features in scope, named
 * @param entities        entities known to the store
 * @param pairs           every pair, strongest first
 */
public record CorrelationReport(
        Instant at,
        String viewId,
        List<String> featureNames,
        List<String> skippedFeatures,
        int entities,
        List<FeatureCorrelation> pairs) {

    public CorrelationReport {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(featureNames, "featureNames");
        Objects.requireNonNull(skippedFeatures, "skippedFeatures");
        Objects.requireNonNull(pairs, "pairs");
        if (entities < 0) {
            throw new IllegalArgumentException(
                    "entities must not be negative, got " + entities);
        }
        featureNames = List.copyOf(featureNames);
        skippedFeatures = List.copyOf(skippedFeatures);
        pairs = List.copyOf(pairs);
        Set<String> numeric = new HashSet<>(featureNames);
        if (numeric.size() != featureNames.size()) {
            throw new IllegalArgumentException(
                    "featureNames contains a duplicate: " + featureNames);
        }
        for (String skipped : skippedFeatures) {
            if (numeric.contains(skipped)) {
                throw new IllegalArgumentException(
                        "feature '" + skipped + "' is both paired and skipped");
            }
        }
        Set<Set<String>> seen = new HashSet<>();
        for (FeatureCorrelation pair : pairs) {
            if (!numeric.contains(pair.featureA())
                    || !numeric.contains(pair.featureB())) {
                throw new IllegalArgumentException(
                        "pair " + pair.featureA() + "/" + pair.featureB()
                                + " names a feature outside the report scope");
            }
            if (!seen.add(Set.of(pair.featureA(), pair.featureB()))) {
                throw new IllegalArgumentException(
                        "duplicate pair " + pair.featureA() + "/"
                                + pair.featureB() + " in one report");
            }
            if (!pair.at().equals(at)) {
                throw new IllegalArgumentException(
                        "pair " + pair.featureA() + "/" + pair.featureB()
                                + " was judged at " + pair.at()
                                + ", not the report instant " + at);
            }
            if (pair.knownEntities() != entities) {
                throw new IllegalArgumentException(
                        "pair " + pair.featureA() + "/" + pair.featureB()
                                + " counted " + pair.knownEntities()
                                + " entities, the report says " + entities);
            }
        }
    }

    /** The pair for two features, in either order, if in scope. */
    public Optional<FeatureCorrelation> pair(String a, String b) {
        return pairs.stream()
                .filter(pair -> (pair.featureA().equals(a)
                                && pair.featureB().equals(b))
                        || (pair.featureA().equals(b)
                                && pair.featureB().equals(a)))
                .findFirst();
    }

    /** The strongest defined pair, if any pair could be judged. */
    public Optional<FeatureCorrelation> strongest() {
        return pairs.stream().filter(FeatureCorrelation::sufficient).findFirst();
    }

    /** Pairs at or beyond {@code threshold} in {@code |pearson|}. */
    public List<FeatureCorrelation> redundantPairs(double threshold) {
        FeatureCorrelation.requireThreshold(threshold);
        return pairs.stream().filter(pair -> pair.redundant(threshold)).toList();
    }

    /** Pairs that could not be judged, with their status saying why. */
    public List<FeatureCorrelation> undefinedPairs() {
        return pairs.stream().filter(pair -> !pair.sufficient()).toList();
    }

    /** Multi-line human summary, strongest pair first. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("correlation at ").append(at)
                .append(viewId.isEmpty() ? "" : " for " + viewId)
                .append(": ").append(pairs.size()).append(" pairs over ")
                .append(entities).append(" entities");
        if (!skippedFeatures.isEmpty()) {
            out.append(", skipped non-numeric ").append(skippedFeatures);
        }
        for (FeatureCorrelation pair : pairs) {
            out.append('\n').append("  ").append(pair.summary());
        }
        return out.toString();
    }
}
