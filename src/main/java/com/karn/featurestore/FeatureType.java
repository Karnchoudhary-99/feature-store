package com.karn.featurestore;

/** The value type a feature holds. Numeric values are stored as {@code double}. */
public enum FeatureType {
    NUMERIC,
    CATEGORICAL,
    BOOLEAN;

    /**
     * Validates a raw value against this type and returns the normalized
     * form the store keeps (numbers become {@link Double}).
     *
     * @throws IllegalArgumentException if the value does not fit the type
     */
    public Object normalize(String featureName, Object value) {
        if (value == null) {
            throw new IllegalArgumentException(
                    "feature '" + featureName + "': value must not be null");
        }
        return switch (this) {
            case NUMERIC -> {
                if (!(value instanceof Number number)) {
                    throw mismatch(featureName, value, "a number");
                }
                double d = number.doubleValue();
                if (!Double.isFinite(d)) {
                    throw new IllegalArgumentException(
                            "feature '" + featureName + "': numeric value must be finite, got " + d);
                }
                yield d;
            }
            case CATEGORICAL -> {
                if (!(value instanceof String s) || s.isBlank()) {
                    throw mismatch(featureName, value, "a non-blank string");
                }
                yield s;
            }
            case BOOLEAN -> {
                if (!(value instanceof Boolean)) {
                    throw mismatch(featureName, value, "a boolean");
                }
                yield value;
            }
        };
    }

    private IllegalArgumentException mismatch(String featureName, Object value, String expected) {
        return new IllegalArgumentException(
                "feature '" + featureName + "' is " + this + " and needs " + expected
                        + ", got " + value.getClass().getSimpleName() + " (" + value + ")");
    }
}
