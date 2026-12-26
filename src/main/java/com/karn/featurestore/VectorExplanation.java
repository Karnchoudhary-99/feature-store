package com.karn.featurestore;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The explanation of one whole vector: every entry's
 * {@link FeatureExplanation} in serving order, for one entity at one
 * instant. It is built by the same judgement serving uses, so
 * {@link #vector()} is identical to the vector the store would serve
 * that entity at that instant — values, order and defaulted names —
 * and the explanation only adds the reasons.
 *
 * @param entityId the entity explained; an unknown entity explains
 *                 as every entry missing, exactly as it would serve
 * @param viewId   the pinned view explained ({@code churn@v2}), or
 *                 empty for an ad-hoc feature list
 * @param at       the read instant judged — point-in-time, so future
 *                 values are invisible to the explanation too
 * @param entries  one explanation per requested feature, in request
 *                 (serving) order; never empty, never duplicated
 */
public record VectorExplanation(
        String entityId, String viewId, Instant at,
        List<FeatureExplanation> entries) {

    public VectorExplanation {
        Objects.requireNonNull(entityId, "entityId");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        Objects.requireNonNull(viewId, "viewId");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(entries, "entries");
        if (entries.isEmpty()) {
            throw new IllegalArgumentException(
                    "a vector explanation needs at least one entry");
        }
        entries = List.copyOf(entries);
        Set<String> seen = new LinkedHashSet<>();
        for (FeatureExplanation entry : entries) {
            if (!seen.add(entry.feature())) {
                throw new IllegalArgumentException(
                        "duplicate feature '" + entry.feature()
                                + "' in vector explanation");
            }
        }
    }

    /** Feature names in serving order — the positional contract. */
    public List<String> names() {
        return entries.stream().map(FeatureExplanation::feature).toList();
    }

    /** The explanation of one entry, if it was requested. */
    public Optional<FeatureExplanation> entry(String featureName) {
        return entries.stream()
                .filter(entry -> entry.feature().equals(featureName))
                .findFirst();
    }

    /** Entries that served a real value. */
    public int observedCount() {
        return (int) entries.stream()
                .filter(entry -> !entry.defaulted()).count();
    }

    /** True when every entry served a real value, no substitutes. */
    public boolean fullyObserved() {
        return observedCount() == entries.size();
    }

    /** Defaulted entry names, in serving order. */
    public List<String> defaultedNames() {
        return entries.stream()
                .filter(FeatureExplanation::defaulted)
                .map(FeatureExplanation::feature)
                .toList();
    }

    /**
     * The vector itself, reconstructed from the entries: identical
     * to what serving returns for this entity, feature list and
     * instant, defaulted names included.
     */
    public FeatureVector vector() {
        Map<String, Object> values = new LinkedHashMap<>();
        Set<String> defaulted = new LinkedHashSet<>();
        for (FeatureExplanation entry : entries) {
            values.put(entry.feature(), entry.value());
            if (entry.defaulted()) {
                defaulted.add(entry.feature());
            }
        }
        return new FeatureVector(
                Collections.unmodifiableMap(values),
                Collections.unmodifiableSet(defaulted));
    }

    /** One line, then one indented line per entry. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("explanation for ").append(entityId)
                .append(viewId.isEmpty() ? "" : " against " + viewId)
                .append(" at ").append(at).append(": ")
                .append(observedCount()).append('/').append(entries.size())
                .append(" observed");
        if (!fullyObserved()) {
            out.append(", defaulted ").append(defaultedNames());
        }
        for (FeatureExplanation entry : entries) {
            out.append('\n').append("  ").append(entry.summary());
        }
        return out.toString();
    }
}
