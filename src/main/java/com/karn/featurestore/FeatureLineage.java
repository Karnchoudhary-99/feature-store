package com.karn.featurestore;

import java.util.List;
import java.util.Objects;

/**
 * Where a feature comes from and what depends on it — the impact
 * analysis a team runs before changing, renaming or retiring a
 * feature ("if {@code spend_7d} stops arriving, what breaks?").
 *
 * <p>Upstream: {@code directInputs} are the features a derived
 * feature reads, in declared order; {@code transitiveInputs} is
 * every feature it ultimately reads, in registration order (which
 * is topological here — a derived feature can only read features
 * registered before it, so dependencies always precede the features
 * built on them); {@code rawInputs} is the ingested subset of that
 * closure, the pipelines that must keep landing for this feature to
 * serve a real value. A raw feature has no inputs and
 * {@code depth} 0; a derived feature's depth is one more than its
 * deepest input's.
 *
 * <p>Downstream: {@code directDependents} are the derived features
 * that read this one, {@code transitiveDependents} every derived
 * feature that ultimately reads it, both in registration order.
 * {@code directViews} are the published view versions naming this
 * feature itself; {@code affectedViews} are every published view
 * version that would change if this feature changed — those naming
 * it or any of its transitive dependents — each naming the view
 * features through which the impact arrives, in view order.
 *
 * <p>Lineage is a pure function of the registry: it reads no
 * history, so it is the same before and after ingestion, erasure
 * or compaction.
 */
public record FeatureLineage(
        String feature,
        boolean derived,
        List<String> directInputs,
        List<String> transitiveInputs,
        List<String> rawInputs,
        List<String> directDependents,
        List<String> transitiveDependents,
        int depth,
        List<ViewUse> directViews,
        List<ViewUse> affectedViews) {

    public FeatureLineage {
        Objects.requireNonNull(feature, "feature");
        directInputs = List.copyOf(Objects.requireNonNull(directInputs, "directInputs"));
        transitiveInputs =
                List.copyOf(Objects.requireNonNull(transitiveInputs, "transitiveInputs"));
        rawInputs = List.copyOf(Objects.requireNonNull(rawInputs, "rawInputs"));
        directDependents =
                List.copyOf(Objects.requireNonNull(directDependents, "directDependents"));
        transitiveDependents = List.copyOf(
                Objects.requireNonNull(transitiveDependents, "transitiveDependents"));
        if (depth < 0) {
            throw new IllegalArgumentException("depth must be >= 0, got " + depth);
        }
        directViews = List.copyOf(Objects.requireNonNull(directViews, "directViews"));
        affectedViews = List.copyOf(Objects.requireNonNull(affectedViews, "affectedViews"));
    }

    /** Whether anything downstream reads this feature. */
    public boolean hasDependents() {
        return !transitiveDependents.isEmpty();
    }

    /** Whether any published view version is affected by this feature. */
    public boolean hasAffectedViews() {
        return !affectedViews.isEmpty();
    }

    /** The affected view pins ({@code churn@v2}), in publication order. */
    public List<String> affectedViewIds() {
        return affectedViews.stream().map(ViewUse::id).toList();
    }

    /**
     * One published view version that uses (or is affected through)
     * a feature: the view, its version, and the view features
     * through which the use/impact arrives, in view order.
     */
    public record ViewUse(String view, int version, List<String> viaFeatures) {

        public ViewUse {
            Objects.requireNonNull(view, "view");
            if (version < 1) {
                throw new IllegalArgumentException(
                        "view '" + view + "': version must be >= 1, got " + version);
            }
            viaFeatures = List.copyOf(Objects.requireNonNull(viaFeatures, "viaFeatures"));
            if (viaFeatures.isEmpty()) {
                throw new IllegalArgumentException(
                        "view '" + view + "@v" + version
                                + "' use must name at least one via feature");
            }
        }

        /** The pin a model records, e.g. {@code churn@v2}. */
        public String id() {
            return view + "@v" + version;
        }
    }
}
