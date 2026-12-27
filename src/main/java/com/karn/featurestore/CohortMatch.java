package com.karn.featurestore;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One entity that satisfied every predicate of a cohort search,
 * with the fresh observed values that satisfied them — so a caller
 * can see <em>why</em> the entity is in the cohort without serving
 * it again and hoping the values have not moved since.
 *
 * <p>Values are keyed by feature in predicate order; a feature
 * bounded by two predicates (a range) appears once, with the one
 * value that satisfied both. Every value here was fresh at the
 * search instant: a default is never a match, even when the
 * default itself would satisfy the predicate.
 *
 * @param entityId the matching entity
 * @param values   fresh observed values by feature, predicate order
 */
public record CohortMatch(String entityId, Map<String, Object> values) {

    public CohortMatch {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(values, "values");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException(
                    "cohort match entity id must not be blank");
        }
        if (values.isEmpty()) {
            throw new IllegalArgumentException(
                    "cohort match for '" + entityId
                            + "' carries no values; a match must show "
                            + "the values that matched");
        }
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "feature name");
            Objects.requireNonNull(entry.getValue(),
                    "value for " + entry.getKey());
        }
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /** One-line human form: {@code user-42 {spend_7d=40.0, plan=pro}}. */
    public String summary() {
        return entityId + " " + values;
    }
}
