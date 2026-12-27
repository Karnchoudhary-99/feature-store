package com.karn.featurestore;

import java.util.ArrayList;
import java.util.List;

/**
 * The text form of cohort predicates, shared by the CLI
 * {@code --where} flag and the HTTP {@code where} parameter so the
 * two surfaces accept exactly the same questions:
 * {@code spend_7d:gte:30;plan:eq:pro} — clauses separated by
 * {@code ;}, each {@code feature:operator:value}. The operator is
 * a {@link CohortOperator} wire name or symbol ({@code gte} or
 * {@code >=}); the value is read against the feature's registered
 * type (numbers for numeric, {@code true}/{@code false} only for
 * boolean, raw text for categorical, which may itself contain
 * {@code :} but not {@code ;}).
 *
 * <p>Strict like the other parsers here: an empty clause, a
 * missing part, an unknown feature or a value of the wrong type
 * is an error naming the clause, never a silently dropped
 * condition — a dropped condition would widen the cohort without
 * anyone noticing.
 */
final class CohortWhere {

    private CohortWhere() {
    }

    static List<CohortPredicate> parse(String raw, FeatureStore store) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "cohort where needs at least one clause like "
                            + "'spend_7d:gte:30'");
        }
        List<CohortPredicate> predicates = new ArrayList<>();
        for (String clause : raw.split(";", -1)) {
            String text = clause.strip();
            if (text.isEmpty()) {
                throw new IllegalArgumentException(
                        "empty cohort clause in '" + raw
                                + "' (clauses look like 'spend_7d:gte:30')");
            }
            String[] parts = text.split(":", 3);
            if (parts.length != 3 || parts[0].isBlank()
                    || parts[1].isBlank() || parts[2].isEmpty()) {
                throw new IllegalArgumentException(
                        "cohort clause '" + text + "' must look like "
                                + "'feature:operator:value', e.g. "
                                + "'spend_7d:gte:30'");
            }
            String feature = parts[0].strip();
            FeatureDef def = store.definition(feature).orElseThrow(() ->
                    new IllegalArgumentException(
                            "unknown feature '" + feature + "' in cohort "
                                    + "clause '" + text + "' (registered: "
                                    + store.featureNames() + ")"));
            CohortOperator operator = CohortOperator.parse(parts[1].strip());
            Object value = parseValue(def.type(), parts[2], feature);
            predicates.add(new CohortPredicate(feature, operator, value));
        }
        return predicates;
    }

    private static Object parseValue(
            FeatureType type, String raw, String featureName) {
        return switch (type) {
            case NUMERIC -> {
                try {
                    yield Double.parseDouble(raw.strip());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(
                            "feature '" + featureName
                                    + "' is numeric and needs a number, got '"
                                    + raw + "'");
                }
            }
            case BOOLEAN -> {
                String text = raw.strip();
                if (text.equals("true")) {
                    yield Boolean.TRUE;
                }
                if (text.equals("false")) {
                    yield Boolean.FALSE;
                }
                throw new IllegalArgumentException(
                        "feature '" + featureName
                                + "' is boolean and needs true or false, got '"
                                + raw + "'");
            }
            case CATEGORICAL -> raw;
        };
    }
}
