package com.karn.featurestore;

import java.time.Duration;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One feature's definition: the single source of truth both online
 * serving and historical retrieval read from.
 *
 * @param name         canonical slug, {@code [a-z][a-z0-9_]*}
 * @param type         value type
 * @param defaultValue substituted when a value is missing or stale;
 *                     must fit {@code type} (numbers normalize to double)
 * @param ttl          how old a value may be before it counts as stale;
 *                     {@code null} means it never goes stale
 * @param constraints  declared value domain (numeric range or
 *                     categorical allowed set); {@code null} means
 *                     unconstrained. The default must satisfy it —
 *                     a default outside its own domain would serve
 *                     exactly the value ingestion rejects.
 */
public record FeatureDef(String name, FeatureType type, Object defaultValue, Duration ttl,
        ValueConstraints constraints) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

    public FeatureDef {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "feature name must match [a-z][a-z0-9_]*, got '" + name + "'");
        }
        defaultValue = type.normalize(name, defaultValue);
        constraints = constraints == null ? ValueConstraints.none() : constraints;
        constraints.validateFor(name, type);
        constraints.check(name, defaultValue);
        if (ttl != null && (ttl.isZero() || ttl.isNegative())) {
            throw new IllegalArgumentException(
                    "feature '" + name + "': ttl must be positive or null, got " + ttl);
        }
    }

    /** Convenience constructor for a feature that never goes stale. */
    public FeatureDef(String name, FeatureType type, Object defaultValue) {
        this(name, type, defaultValue, null, null);
    }

    /** Convenience constructor for an unconstrained feature. */
    public FeatureDef(String name, FeatureType type, Object defaultValue, Duration ttl) {
        this(name, type, defaultValue, ttl, null);
    }

    /** Convenience constructor for a constrained feature that never goes stale. */
    public FeatureDef(String name, FeatureType type, Object defaultValue,
            ValueConstraints constraints) {
        this(name, type, defaultValue, null, constraints);
    }
}
