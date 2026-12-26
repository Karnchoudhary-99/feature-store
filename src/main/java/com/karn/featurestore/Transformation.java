package com.karn.featurestore;

import java.util.Map;

/**
 * Computes a derived feature's value from its inputs.
 *
 * <p>The map handed to {@link #apply} contains exactly the inputs the
 * {@link DerivedFeature} declares, each already resolved for the same
 * entity at the same instant — online for serving, point-in-time for
 * training — so a transformation cannot see a value from the future
 * and training/serving skew has nowhere to hide. If any input is
 * missing or stale the transformation is not called at all: the
 * derived feature is unavailable and vector assembly substitutes its
 * declared default, naming it as defaulted.
 *
 * <p>The returned value is validated against the derived feature's
 * declared {@link FeatureType}. A result that does not fit (wrong
 * type, non-finite number, {@code null}) — or a transformation that
 * throws — makes the derived feature unavailable for that read rather
 * than failing the whole vector: one bad derivation must not take
 * down serving for every other feature in the view. Built-in
 * transformations for the common shapes live in {@link Transformations}.
 *
 * <p>Transformations run under the store's read lock on the serving
 * thread, so they must be pure, fast functions of their inputs: one
 * that tries to mutate the store is refused rather than deadlocking,
 * and one that blocks blocks the writers queued behind it.
 */
@FunctionalInterface
public interface Transformation {

    /**
     * @param inputs input feature name to resolved value, in the order
     *               the derived feature declares them
     * @return the derived value; validated against the declared type
     */
    Object apply(Map<String, Object> inputs);
}
