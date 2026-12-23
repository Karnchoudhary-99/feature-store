package com.karn.featurestore;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A named, versioned, ordered set of features — the contract a model
 * pins to. A model trained against {@code churn@v1} must be served
 * exactly those features, in exactly that order, forever; evolving the
 * set means publishing {@code churn@v2}, never editing v1 in place.
 *
 * <p>Order is part of the contract: many models consume the vector
 * positionally, so reordering features is as breaking as removing one
 * (see {@link FeatureViewDiff}).
 *
 * @param name        canonical slug, {@code [a-z][a-z0-9_]*}
 * @param version     positive, increasing per name (enforced by the store)
 * @param features    feature names in serving order; non-empty, no duplicates
 * @param description what the view is for; {@code null} becomes empty
 */
public record FeatureView(String name, int version, List<String> features, String description) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

    public FeatureView {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(features, "features");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "view name must match [a-z][a-z0-9_]*, got '" + name + "'");
        }
        if (version < 1) {
            throw new IllegalArgumentException(
                    "view '" + name + "': version must be >= 1, got " + version);
        }
        if (features.isEmpty()) {
            throw new IllegalArgumentException(
                    "view '" + name + "' v" + version + ": a view needs at least one feature");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String feature : features) {
            Objects.requireNonNull(feature, "feature name in view '" + name + "'");
            if (!NAME.matcher(feature).matches()) {
                throw new IllegalArgumentException(
                        "view '" + name + "': feature name must match [a-z][a-z0-9_]*, got '"
                                + feature + "'");
            }
            if (!seen.add(feature)) {
                throw new IllegalArgumentException(
                        "view '" + name + "' v" + version + ": duplicate feature '" + feature + "'");
            }
        }
        features = List.copyOf(features);
        description = description == null ? "" : description.strip();
    }

    /** Convenience constructor without a description. */
    public FeatureView(String name, int version, List<String> features) {
        this(name, version, features, "");
    }

    /** The pin a model records, e.g. {@code churn@v2}. */
    public String id() {
        return name + "@v" + version;
    }

    public boolean contains(String featureName) {
        return features.contains(featureName);
    }

    public int size() {
        return features.size();
    }

    /**
     * What changes if a consumer moves from this version to {@code other}
     * (which must be another version of the same view).
     */
    public FeatureViewDiff diffTo(FeatureView other) {
        Objects.requireNonNull(other, "other");
        if (!name.equals(other.name)) {
            throw new IllegalArgumentException(
                    "cannot diff views of different names: '" + name + "' vs '" + other.name + "'");
        }
        List<String> added = other.features.stream()
                .filter(f -> !features.contains(f)).toList();
        List<String> removed = features.stream()
                .filter(f -> !other.features.contains(f)).toList();
        List<String> keptInOtherOrder = other.features.stream()
                .filter(features::contains).toList();
        List<String> keptInThisOrder = features.stream()
                .filter(other.features::contains).toList();
        boolean reordered = !keptInThisOrder.equals(keptInOtherOrder);
        // Non-breaking for a positional consumer only when the old list
        // survives as a prefix of the new one (pure append, or identical).
        boolean breaking = other.features.size() < features.size()
                || !other.features.subList(0, features.size()).equals(features);
        return new FeatureViewDiff(
                id(), other.id(), added, removed, keptInOtherOrder, reordered, breaking);
    }
}
