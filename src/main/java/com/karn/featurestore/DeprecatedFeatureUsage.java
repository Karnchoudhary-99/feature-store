package com.karn.featurestore;

import java.util.List;
import java.util.Objects;

/**
 * Where a deprecated feature is still load-bearing: the published
 * view versions naming it directly, and every published version
 * that would change if it disappeared — those naming it or a
 * derived feature built on it. This is the retirement checklist:
 * deprecation stops new dependence, and this report names the old
 * dependence that remains, so a team can see exactly which pinned
 * models still need the feature (and its replacement migration)
 * before the history is ever allowed to age out.
 *
 * <p>A deprecated feature with no affected views is fully
 * retired — nothing published reads it, directly or through a
 * derived feature.
 */
public record DeprecatedFeatureUsage(
        FeatureDeprecation deprecation,
        List<FeatureLineage.ViewUse> directViews,
        List<FeatureLineage.ViewUse> affectedViews) {

    public DeprecatedFeatureUsage {
        Objects.requireNonNull(deprecation, "deprecation");
        directViews = List.copyOf(Objects.requireNonNull(directViews, "directViews"));
        affectedViews = List.copyOf(Objects.requireNonNull(affectedViews, "affectedViews"));
    }

    /** The deprecated feature's name. */
    public String feature() {
        return deprecation.feature();
    }

    /** Whether any published view version still depends on it. */
    public boolean stillInUse() {
        return !affectedViews.isEmpty();
    }

    /** Affected view ids ({@code churn@v2}), in publication order. */
    public List<String> affectedViewIds() {
        return affectedViews.stream().map(FeatureLineage.ViewUse::id).toList();
    }

    /** One line for logs and demos. */
    public String summary() {
        return deprecation.summary() + (stillInUse()
                ? "; still used by " + affectedViewIds()
                : "; no published view uses it — fully retired");
    }
}
