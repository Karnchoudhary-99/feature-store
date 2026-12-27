package com.karn.featurestore;

import java.util.Locale;

/**
 * How a {@link CohortPredicate} compares an entity's fresh observed
 * value with the value the caller asked for. Ordering operators
 * ({@code lt/lte/gt/gte}) are numeric-only — "plan greater than pro"
 * is a mistake to refuse, not a comparison to invent an ordering
 * for — while {@code eq/ne} work for every feature type.
 */
public enum CohortOperator {
    EQ("eq", "="),
    NE("ne", "!="),
    LT("lt", "<"),
    LTE("lte", "<="),
    GT("gt", ">"),
    GTE("gte", ">=");

    private final String wireName;
    private final String symbol;

    CohortOperator(String wireName, String symbol) {
        this.wireName = wireName;
        this.symbol = symbol;
    }

    /** The name CLI/HTTP/JSON use: {@code eq}, {@code gte}, … */
    public String wireName() {
        return wireName;
    }

    /** The human symbol: {@code =}, {@code >=}, … */
    public String symbol() {
        return symbol;
    }

    /** Whether this operator needs numeric values on both sides. */
    public boolean ordering() {
        return this != EQ && this != NE;
    }

    /**
     * Parses a wire name or symbol ({@code gte} or {@code >=}),
     * case-insensitively for the name.
     *
     * @throws IllegalArgumentException naming the valid operators
     */
    public static CohortOperator parse(String raw) {
        if (raw != null) {
            String text = raw.strip().toLowerCase(Locale.ROOT);
            for (CohortOperator operator : values()) {
                if (operator.wireName.equals(text)
                        || operator.symbol.equals(text)) {
                    return operator;
                }
            }
        }
        throw new IllegalArgumentException(
                "unknown cohort operator '" + raw
                        + "' (expected eq, ne, lt, lte, gt or gte)");
    }

    /**
     * Whether {@code actual} satisfies this operator against
     * {@code expected}. Numeric values compare as doubles, so an
     * ingested {@code 30} matches a predicate value of {@code 30.0};
     * other types compare by equality. Callers validate the types
     * against the feature definition first — a mismatch here is a
     * programming error and is refused rather than read as "no
     * match", which would silently empty a cohort.
     */
    public boolean test(Object actual, Object expected) {
        if (actual instanceof Number left && expected instanceof Number right) {
            int compared = Double.compare(
                    left.doubleValue(), right.doubleValue());
            return switch (this) {
                case EQ -> compared == 0;
                case NE -> compared != 0;
                case LT -> compared < 0;
                case LTE -> compared <= 0;
                case GT -> compared > 0;
                case GTE -> compared >= 0;
            };
        }
        if (ordering()) {
            throw new IllegalArgumentException(
                    "operator " + wireName + " needs numeric values, got "
                            + typeName(actual) + " and " + typeName(expected));
        }
        if (actual == null || expected == null
                || actual.getClass() != expected.getClass()) {
            throw new IllegalArgumentException(
                    "operator " + wireName + " needs values of one type, got "
                            + typeName(actual) + " and " + typeName(expected));
        }
        return this == EQ ? actual.equals(expected) : !actual.equals(expected);
    }

    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }
}
