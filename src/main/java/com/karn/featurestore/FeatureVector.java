package com.karn.featurestore;

import java.util.Map;
import java.util.Set;

/**
 * An assembled feature vector: values in request order, plus the names
 * whose entry is the declared default rather than a served value
 * (because the real value was missing or stale).
 */
public record FeatureVector(Map<String, Object> values, Set<String> defaulted) {

    /** Feature names in vector (serving) order — the positional contract. */
    public java.util.List<String> names() {
        return java.util.List.copyOf(values.keySet());
    }

    public int size() {
        return values.size();
    }

    public Object get(String featureName) {
        return values.get(featureName);
    }

    public boolean wasDefaulted(String featureName) {
        return defaulted.contains(featureName);
    }
}
