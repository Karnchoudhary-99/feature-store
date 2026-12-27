package com.karn.featurestore;

import java.time.Instant;
import java.util.Objects;

/**
 * How two numeric features move together across entities at one
 * instant — the redundancy question a model owner asks before
 * paying to maintain both: if {@code spend_7d} and
 * {@code txn_count_7d} correlate at 0.98, one of them is mostly
 * carrying the other's signal.
 *
 * <p>An entity contributes a pair only when <em>both</em> features
 * would serve a real, fresh value for it at {@code at} — judged by
 * the same rules serving uses, so a stale, missing or unavailable
 * entry never enters the calculation and a default is never
 * mistaken for an observation. (Correlating defaults would invent
 * agreement between two features that merely stopped arriving for
 * the same entities.) The exclusion counts say how much of the
 * population the coefficient actually describes:
 * {@code pairedEntities + onlyA + onlyB + neither} is always
 * {@code knownEntities}.
 *
 * <p>Two coefficients, because they answer different questions.
 * Pearson measures linear agreement and is dragged by outliers;
 * Spearman (Pearson over average ranks, ties sharing their mean
 * rank) measures monotone agreement and is not. A pair with high
 * Spearman and modest Pearson moves together but not in a straight
 * line — dropping one still loses the shape.
 *
 * <p>Undefined is stated, never faked as zero. Fewer than
 * {@link #MIN_PAIRED} paired entities is
 * {@link Status#INSUFFICIENT_DATA} (two points always correlate at
 * exactly ±1, which says nothing), and a constant series on either
 * side is {@link Status#CONSTANT} — correlation with a constant is
 * mathematically undefined, not 0. In both cases the coefficients
 * are {@code null}.
 *
 * @param featureA       first feature
 * @param featureB       second feature (distinct from the first)
 * @param derivedA       whether the first feature is derived
 * @param derivedB       whether the second feature is derived
 * @param at             the instant judged, point-in-time
 * @param knownEntities  entities known to the store
 * @param pairedEntities entities fresh on both features
 * @param onlyA          entities fresh on the first only
 * @param onlyB          entities fresh on the second only
 * @param neither        entities fresh on neither
 * @param status         whether a coefficient could be computed
 * @param pearson        Pearson coefficient in [-1, 1], or null
 * @param spearman       Spearman coefficient in [-1, 1], or null
 */
public record FeatureCorrelation(
        String featureA,
        String featureB,
        boolean derivedA,
        boolean derivedB,
        Instant at,
        int knownEntities,
        int pairedEntities,
        int onlyA,
        int onlyB,
        int neither,
        Status status,
        Double pearson,
        Double spearman) {

    /** Paired entities needed before a coefficient means anything. */
    public static final int MIN_PAIRED = 3;

    /** Whether a coefficient could be computed, and if not, why. */
    public enum Status {
        OK("ok"),
        INSUFFICIENT_DATA("insufficient_data"),
        CONSTANT("constant");

        private final String wireName;

        Status(String wireName) {
            this.wireName = wireName;
        }

        /** The name this status carries in JSON. */
        public String wireName() {
            return wireName;
        }
    }

    public FeatureCorrelation {
        Objects.requireNonNull(featureA, "featureA");
        Objects.requireNonNull(featureB, "featureB");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(status, "status");
        if (featureA.isBlank() || featureB.isBlank()) {
            throw new IllegalArgumentException(
                    "correlated feature names must not be blank");
        }
        if (featureA.equals(featureB)) {
            throw new IllegalArgumentException(
                    "a feature does not correlate with itself here: '"
                            + featureA + "' (that is always exactly 1"
                            + " and says nothing about redundancy)");
        }
        int[] counts = {knownEntities, pairedEntities, onlyA, onlyB, neither};
        for (int count : counts) {
            if (count < 0) {
                throw new IllegalArgumentException(
                        "correlation counts must not be negative");
            }
        }
        if (pairedEntities + onlyA + onlyB + neither != knownEntities) {
            throw new IllegalArgumentException(
                    "paired + onlyA + onlyB + neither ("
                            + (pairedEntities + onlyA + onlyB + neither)
                            + ") must equal knownEntities (" + knownEntities + ")");
        }
        switch (status) {
            case OK -> {
                if (pairedEntities < MIN_PAIRED) {
                    throw new IllegalArgumentException(
                            "an ok correlation needs at least " + MIN_PAIRED
                                    + " paired entities, got " + pairedEntities);
                }
                requireCoefficient(pearson, "pearson");
                requireCoefficient(spearman, "spearman");
            }
            case INSUFFICIENT_DATA -> {
                if (pairedEntities >= MIN_PAIRED) {
                    throw new IllegalArgumentException(
                            "insufficient_data with " + pairedEntities
                                    + " paired entities is a contradiction");
                }
                requireUndefined(pearson, spearman, status);
            }
            case CONSTANT -> {
                if (pairedEntities < MIN_PAIRED) {
                    throw new IllegalArgumentException(
                            "constant with " + pairedEntities + " paired"
                                    + " entities is insufficient_data first");
                }
                requireUndefined(pearson, spearman, status);
            }
        }
    }

    private static void requireCoefficient(Double value, String name) {
        if (value == null || !Double.isFinite(value)
                || value < -1.0 || value > 1.0) {
            throw new IllegalArgumentException(
                    name + " must be a finite coefficient in [-1, 1], got "
                            + value);
        }
    }

    private static void requireUndefined(
            Double pearson, Double spearman, Status status) {
        if (pearson != null || spearman != null) {
            throw new IllegalArgumentException(
                    status.wireName() + " correlation must carry null"
                            + " coefficients, not invented ones");
        }
    }

    /** Whether a coefficient was computed. */
    public boolean sufficient() {
        return status == Status.OK;
    }

    /** {@code |pearson|}, or null when undefined. */
    public Double absPearson() {
        return pearson == null ? null : Math.abs(pearson);
    }

    /** Fraction of known entities the coefficient describes. */
    public double pairedRate() {
        return knownEntities == 0
                ? 0.0 : (double) pairedEntities / knownEntities;
    }

    /**
     * Plain-words strength of the linear relationship —
     * {@code very_strong} / {@code strong} / {@code moderate} /
     * {@code weak} / {@code negligible} — or null when undefined.
     * A label for scanning a report, never a substitute for the
     * coefficient and the paired count beside it.
     */
    public String strength() {
        if (pearson == null) {
            return null;
        }
        double abs = Math.abs(pearson);
        if (abs >= 0.9) {
            return "very_strong";
        }
        if (abs >= 0.7) {
            return "strong";
        }
        if (abs >= 0.4) {
            return "moderate";
        }
        if (abs >= 0.2) {
            return "weak";
        }
        return "negligible";
    }

    /** {@code positive} / {@code negative} / {@code none}, or null. */
    public String direction() {
        if (pearson == null) {
            return null;
        }
        if (pearson > 0) {
            return "positive";
        }
        return pearson < 0 ? "negative" : "none";
    }

    /**
     * Whether {@code |pearson|} reaches {@code threshold} — the
     * redundancy gate. An undefined pair is never redundant: no
     * evidence of duplication is not evidence of independence, and
     * the status says which one it is.
     */
    public boolean redundant(double threshold) {
        requireThreshold(threshold);
        return pearson != null && Math.abs(pearson) >= threshold;
    }

    /** One-line human summary, for logs and the demo. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append(featureA).append(" ~ ").append(featureB).append(": ");
        if (sufficient()) {
            out.append(String.format(java.util.Locale.ROOT,
                    "pearson %.3f, spearman %.3f (%s %s, ",
                    pearson, spearman, strength(), direction()));
        } else {
            out.append("undefined (").append(status.wireName()).append(", ");
        }
        return out.append(pairedEntities).append('/').append(knownEntities)
                .append(" entities paired)").toString();
    }

    static void requireThreshold(double threshold) {
        if (!Double.isFinite(threshold) || threshold <= 0.0 || threshold > 1.0) {
            throw new IllegalArgumentException(
                    "correlation threshold must be in (0, 1], got " + threshold);
        }
    }
}
