package com.karn.featurestore;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The distribution of one feature's observed values over a window
 * {@code [from, to)}: what the feature actually looked like while
 * the model was being served, as opposed to what it was supposed to
 * look like when the model was trained.
 *
 * <p>An <em>observation</em> is one ingested value whose event time
 * falls in the window — {@code from} inclusive, {@code to}
 * exclusive, so adjacent windows tile without double-counting the
 * boundary instant. Defaults are never observations: a missing or
 * stale value contributes nothing, exactly as it contributes nothing
 * real to a served vector. A derived feature is never ingested, so
 * it is sampled at each distinct instant inside the window when one
 * of its (transitive) raw inputs was updated for an entity, resolved
 * point-in-time at that instant under the inputs' TTLs — the value
 * serving would have computed just after that update. An update
 * instant where the derived value cannot be computed (an input
 * missing or stale, or the transformation failing) counts as
 * {@code unavailable} rather than being silently dropped, so a
 * broken derivation cannot flatter its own distribution by only
 * reporting the instants that worked.
 *
 * <p>{@code knownEntities} counts entities with at least one
 * ingested value (of any feature) before {@code to} — the
 * population that could have contributed — so {@link #coverage()}
 * separates "the feature shifted" from "the feature stopped
 * arriving". An entity first seen after the window is not counted
 * against it.
 *
 * @param featureName    the feature this row describes
 * @param type           its declared type
 * @param derived        whether it is computed from inputs
 * @param from           window start, inclusive
 * @param to             window end, exclusive
 * @param observations   values observed in the window
 * @param entities       distinct entities contributing an observation
 * @param knownEntities  entities known before {@code to}
 * @param unavailable    derived sample instants that could not be
 *                       computed; always 0 for a raw feature
 * @param numeric        numeric summary, present exactly when the
 *                       feature is numeric and observed at least once
 * @param categoryCounts per-category counts for categorical and
 *                       boolean features ({@code "true"} /
 *                       {@code "false"}), most frequent first;
 *                       empty for numeric features
 */
public record FeatureDistribution(
        String featureName,
        FeatureType type,
        boolean derived,
        Instant from,
        Instant to,
        int observations,
        int entities,
        int knownEntities,
        int unavailable,
        NumericStats numeric,
        Map<String, Integer> categoryCounts) {

    /** Summary statistics of a numeric feature's observed values. */
    public record NumericStats(
            double min,
            double max,
            double mean,
            double stdDev,
            double median,
            double p25,
            double p75,
            double p90) {

        public NumericStats {
            double[] all = {min, max, mean, stdDev, median, p25, p75, p90};
            for (double value : all) {
                if (!Double.isFinite(value)) {
                    throw new IllegalArgumentException(
                            "numeric stats must be finite, got " + value);
                }
            }
            if (!(min <= p25 && p25 <= median && median <= p75
                    && p75 <= p90 && p90 <= max)) {
                throw new IllegalArgumentException(
                        "numeric stats must satisfy min <= p25 <= median"
                                + " <= p75 <= p90 <= max");
            }
            if (mean < min || mean > max) {
                throw new IllegalArgumentException(
                        "numeric mean " + mean + " outside [" + min + ", " + max + "]");
            }
            if (stdDev < 0) {
                throw new IllegalArgumentException(
                        "numeric stdDev must not be negative, got " + stdDev);
            }
        }

        /** Interquartile range, {@code p75 - p25}. */
        public double iqr() {
            return p75 - p25;
        }
    }

    public FeatureDistribution {
        Objects.requireNonNull(featureName, "featureName");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(categoryCounts, "categoryCounts");
        if (featureName.isBlank()) {
            throw new IllegalArgumentException("featureName must not be blank");
        }
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException(
                    "distribution window for '" + featureName
                            + "' must satisfy from < to, got [" + from + ", " + to + ")");
        }
        if (observations < 0 || entities < 0 || knownEntities < 0 || unavailable < 0) {
            throw new IllegalArgumentException(
                    "distribution counts must not be negative for '" + featureName + "'");
        }
        if (observations == 0 && entities != 0) {
            throw new IllegalArgumentException(
                    "distribution for '" + featureName + "' has no observations but "
                            + entities + " contributing entities");
        }
        if (observations > 0 && (entities < 1 || entities > observations)) {
            throw new IllegalArgumentException(
                    "distribution for '" + featureName + "' has " + entities
                            + " entities behind " + observations + " observations");
        }
        if (knownEntities < entities) {
            throw new IllegalArgumentException(
                    "distribution for '" + featureName + "' counts " + entities
                            + " contributing entities but only " + knownEntities + " known");
        }
        if (!derived && unavailable != 0) {
            throw new IllegalArgumentException(
                    "raw feature '" + featureName + "' cannot have unavailable samples");
        }
        boolean numericExpected = type == FeatureType.NUMERIC && observations > 0;
        if (numericExpected != (numeric != null)) {
            throw new IllegalArgumentException(
                    "numeric stats for '" + featureName
                            + "' must be present exactly for an observed numeric feature");
        }
        int categorised = 0;
        for (Map.Entry<String, Integer> entry : categoryCounts.entrySet()) {
            Objects.requireNonNull(entry.getKey(), "category");
            Objects.requireNonNull(entry.getValue(), "category count");
            if (entry.getValue() <= 0) {
                throw new IllegalArgumentException(
                        "category '" + entry.getKey() + "' of '" + featureName
                                + "' has a non-positive count");
            }
            categorised += entry.getValue();
        }
        if (type == FeatureType.NUMERIC && categorised != 0) {
            throw new IllegalArgumentException(
                    "numeric feature '" + featureName + "' cannot carry category counts");
        }
        if (type != FeatureType.NUMERIC && categorised != observations) {
            throw new IllegalArgumentException(
                    "category counts for '" + featureName + "' sum to " + categorised
                            + ", not the " + observations + " observations");
        }
        categoryCounts = Collections.unmodifiableMap(new LinkedHashMap<>(categoryCounts));
    }

    /** Whether anything was observed in the window at all. */
    public boolean observed() {
        return observations > 0;
    }

    /**
     * Fraction of known entities contributing at least one
     * observation, 0–1. Zero when no entity was known — an empty
     * population is not full coverage.
     */
    public double coverage() {
        return knownEntities == 0 ? 0.0 : (double) entities / knownEntities;
    }

    /** Per-category share of observations, most frequent first. */
    public Map<String, Double> categoryShares() {
        Map<String, Double> shares = new LinkedHashMap<>();
        categoryCounts.forEach((category, count) ->
                shares.put(category, (double) count / observations));
        return Collections.unmodifiableMap(shares);
    }

    /** Distinct categories observed; 0 for a numeric feature. */
    public int distinctCategories() {
        return categoryCounts.size();
    }

    /** The most frequent category, if any was observed. */
    public Optional<String> topCategory() {
        return categoryCounts.keySet().stream().findFirst();
    }

    /** Share of observations in the top category; 0 when none. */
    public double topShare() {
        return categoryCounts.values().stream().findFirst()
                .map(count -> (double) count / observations)
                .orElse(0.0);
    }

    /** One line for logs and dashboards. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append(featureName).append(" [").append(from).append(", ")
                .append(to).append("): ").append(observations)
                .append(" observations, ").append(entities).append('/')
                .append(knownEntities).append(" entities");
        if (unavailable > 0) {
            out.append(", ").append(unavailable).append(" unavailable");
        }
        if (numeric != null) {
            out.append(", mean=").append(round(numeric.mean()))
                    .append(" median=").append(round(numeric.median()))
                    .append(" p90=").append(round(numeric.p90()))
                    .append(" stdDev=").append(round(numeric.stdDev()));
        } else if (!categoryCounts.isEmpty()) {
            out.append(", top=").append(topCategory().orElse(""))
                    .append(" (").append(Math.round(topShare() * 100)).append("%)");
        }
        return out.toString();
    }

    private static String round(double value) {
        return String.valueOf(Math.round(value * 1000.0) / 1000.0);
    }
}
