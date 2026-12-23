package com.karn.featurestore;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A feature computed from other features instead of ingested: the
 * definition (name, type, default) plus the inputs it reads and the
 * transformation that combines them. {@code avg_txn_value} derived
 * from {@code spend_7d / txn_count_7d} is the canonical example.
 *
 * <p>Derived features are first-class: they can be named in a
 * {@link FeatureView}, served online, read point-in-time for training
 * rows, and used as inputs to further derived features. What they
 * cannot be is ingested — there is no stored history to write to, and
 * accepting a write would create a second, divergent definition of
 * the value. Inputs must already be registered when the derived
 * feature is registered, which makes cycles impossible by
 * construction: a feature can only read features defined before it.
 *
 * <p>The definition's TTL is not used for derived features: freshness
 * is inherited from the inputs, each judged by its own TTL at the
 * read instant. Declare the TTL on the raw inputs.
 *
 * @param definition name, type and default, as for a raw feature
 * @param inputs     feature names the transformation reads; at least
 *                   one, no duplicates, never the feature itself
 * @param transformation computes the value from the resolved inputs
 */
public record DerivedFeature(
        FeatureDef definition, List<String> inputs, Transformation transformation) {

    public DerivedFeature {
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(inputs, "inputs");
        Objects.requireNonNull(transformation, "transformation");
        if (inputs.isEmpty()) {
            throw new IllegalArgumentException(
                    "derived feature '" + definition.name() + "' needs at least one input");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String input : inputs) {
            Objects.requireNonNull(input, "input");
            if (input.isBlank()) {
                throw new IllegalArgumentException(
                        "derived feature '" + definition.name() + "' has a blank input name");
            }
            if (input.equals(definition.name())) {
                throw new IllegalArgumentException(
                        "derived feature '" + definition.name()
                                + "' cannot be its own input");
            }
            if (!seen.add(input)) {
                throw new IllegalArgumentException(
                        "derived feature '" + definition.name()
                                + "' lists input '" + input + "' twice");
            }
        }
        inputs = List.copyOf(inputs);
    }

    /** The derived feature's name. */
    public String name() {
        return definition.name();
    }
}
