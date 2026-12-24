package com.karn.featurestore;

import java.util.List;
import java.util.Objects;

/**
 * How far one feature's distribution moved between a baseline
 * window and a current window: the early warning that the data a
 * model is being fed no longer looks like the data it was trained
 * on, visible before accuracy degrades enough to notice.
 *
 * <p>The headline score is the Population Stability Index (PSI),
 * the standard drift measure, computed for every type: numeric
 * features are binned on the baseline's deciles, categorical and
 * boolean features on their categories, and PSI sums
 * {@code (actual - expected) * ln(actual / expected)} over bins
 * with a small floor on empty-bin shares so a bin appearing or
 * vanishing is large but finite. The conventional reading is the
 * status: below 0.1 stable, 0.1–0.25 moderate, 0.25 and above a
 * significant shift. Type-specific detail rides alongside:
 *
 * <ul>
 *   <li>numeric — the two-sample Kolmogorov–Smirnov statistic (the
 *       largest gap between the two empirical CDFs, 0–1), mean and
 *       median shift (current minus baseline), and the mean shift
 *       standardised by the pooled standard deviation (an effect
 *       size; {@code null} when both windows are constant but at
 *       different values, where the ratio is undefined and the raw
 *       shift says it plainly);</li>
 *   <li>categorical / boolean — total variation distance (half the
 *       summed absolute share movement, 0–1), categories that
 *       appeared or disappeared, and the category whose share moved
 *       most, with its signed shift.</li>
 * </ul>
 *
 * <p>An empty window on either side is
 * {@link Status#INSUFFICIENT_DATA} with every metric {@code null}:
 * no observations is not evidence of stability, and a monitor that
 * reads "stable" over an empty window is how a dead pipeline hides
 * behind a green dashboard. The two windows may overlap or be in
 * either order — the comparison is the caller's to frame — but
 * each must itself be a valid {@code [from, to)} window.
 *
 * @param featureName               the feature compared
 * @param type                      its declared type
 * @param derived                   whether it is computed from inputs
 * @param baseline                  distribution over the baseline window
 * @param current                   distribution over the current window
 * @param psi                       Population Stability Index, or
 *                                  {@code null} if either window is empty
 * @param ksStatistic               numeric only: KS statistic, else null
 * @param totalVariation            categorical/boolean only: total
 *                                  variation distance, else null
 * @param meanShift                 numeric only: current mean minus
 *                                  baseline mean, else null
 * @param standardizedMeanShift     numeric only: mean shift over the
 *                                  pooled stdDev, null when undefined
 * @param medianShift               numeric only: current median minus
 *                                  baseline median, else null
 * @param newCategories             categories in current but not
 *                                  baseline, sorted
 * @param disappearedCategories     categories in baseline but not
 *                                  current, sorted
 * @param largestShareShiftCategory category whose share moved most,
 *                                  or {@code null} for numeric/empty
 * @param largestShareShift         its signed share shift (current
 *                                  minus baseline), or {@code null}
 */
public record FeatureDrift(
        String featureName,
        FeatureType type,
        boolean derived,
        FeatureDistribution baseline,
        FeatureDistribution current,
        Double psi,
        Double ksStatistic,
        Double totalVariation,
        Double meanShift,
        Double standardizedMeanShift,
        Double medianShift,
        List<String> newCategories,
        List<String> disappearedCategories,
        String largestShareShiftCategory,
        Double largestShareShift) {

    /** One-word reading of the PSI score; see the class docs. */
    public enum Status {
        /** Either window observed nothing — no verdict is possible. */
        INSUFFICIENT_DATA,
        /** PSI below 0.1: the feature looks like itself. */
        STABLE,
        /** PSI 0.1 to below 0.25: movement worth watching. */
        MODERATE,
        /** PSI 0.25 and above: the feature has shifted. */
        SIGNIFICANT
    }

    /** PSI at or above this is {@link Status#MODERATE}. */
    public static final double MODERATE_PSI = 0.1;
    /** PSI at or above this is {@link Status#SIGNIFICANT}. */
    public static final double SIGNIFICANT_PSI = 0.25;

    public FeatureDrift {
        Objects.requireNonNull(featureName, "featureName");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(newCategories, "newCategories");
        Objects.requireNonNull(disappearedCategories, "disappearedCategories");
        for (FeatureDistribution side : List.of(baseline, current)) {
            if (!side.featureName().equals(featureName) || side.type() != type
                    || side.derived() != derived) {
                throw new IllegalArgumentException(
                        "drift side for '" + side.featureName()
                                + "' does not describe '" + featureName + "'");
            }
        }
        boolean comparable = baseline.observed() && current.observed();
        if (comparable != (psi != null)) {
            throw new IllegalArgumentException(
                    "PSI for '" + featureName
                            + "' must be present exactly when both windows observed data");
        }
        if (psi != null && (!Double.isFinite(psi) || psi < 0)) {
            throw new IllegalArgumentException(
                    "PSI for '" + featureName + "' must be finite and non-negative");
        }
        boolean numeric = type == FeatureType.NUMERIC;
        if (comparable && numeric
                && (ksStatistic == null || meanShift == null || medianShift == null)) {
            throw new IllegalArgumentException(
                    "numeric drift for '" + featureName + "' needs KS and shift metrics");
        }
        if ((!comparable || !numeric)
                && (ksStatistic != null || meanShift != null || medianShift != null
                        || standardizedMeanShift != null)) {
            throw new IllegalArgumentException(
                    "numeric drift metrics do not belong on '" + featureName + "'");
        }
        if (comparable && !numeric && totalVariation == null) {
            throw new IllegalArgumentException(
                    "categorical drift for '" + featureName + "' needs total variation");
        }
        if ((!comparable || numeric) && totalVariation != null) {
            throw new IllegalArgumentException(
                    "total variation does not belong on '" + featureName + "'");
        }
        if (ksStatistic != null && (ksStatistic < 0 || ksStatistic > 1)) {
            throw new IllegalArgumentException(
                    "KS statistic for '" + featureName + "' must be within 0-1");
        }
        if (totalVariation != null && (totalVariation < 0 || totalVariation > 1)) {
            throw new IllegalArgumentException(
                    "total variation for '" + featureName + "' must be within 0-1");
        }
        if ((largestShareShiftCategory == null) != (largestShareShift == null)) {
            throw new IllegalArgumentException(
                    "largest share shift for '" + featureName
                            + "' needs its category and value together");
        }
        if (comparable && !numeric && largestShareShiftCategory == null) {
            throw new IllegalArgumentException(
                    "categorical drift for '" + featureName
                            + "' needs its largest share shift");
        }
        if ((!comparable || numeric) && largestShareShiftCategory != null) {
            throw new IllegalArgumentException(
                    "share shifts do not belong on '" + featureName + "'");
        }
        newCategories = List.copyOf(newCategories);
        disappearedCategories = List.copyOf(disappearedCategories);
    }

    /** The headline drift score (PSI), or {@code null} if unjudgeable. */
    public Double score() {
        return psi;
    }

    /** One-word reading of the score; see {@link Status}. */
    public Status status() {
        if (psi == null) {
            return Status.INSUFFICIENT_DATA;
        }
        if (psi >= SIGNIFICANT_PSI) {
            return Status.SIGNIFICANT;
        }
        if (psi >= MODERATE_PSI) {
            return Status.MODERATE;
        }
        return Status.STABLE;
    }

    /** Whether the feature moved at least moderately. */
    public boolean drifted() {
        Status status = status();
        return status == Status.MODERATE || status == Status.SIGNIFICANT;
    }

    /** One line for logs and dashboards. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append(featureName).append(": ").append(status())
                .append(" baseline=").append(baseline.observations())
                .append(" current=").append(current.observations());
        if (psi != null) {
            out.append(" psi=").append(round(psi));
        }
        if (ksStatistic != null) {
            out.append(" ks=").append(round(ksStatistic))
                    .append(" meanShift=").append(round(meanShift));
        }
        if (totalVariation != null) {
            out.append(" tvd=").append(round(totalVariation));
        }
        if (!newCategories.isEmpty()) {
            out.append(" new=").append(newCategories);
        }
        if (!disappearedCategories.isEmpty()) {
            out.append(" gone=").append(disappearedCategories);
        }
        return out.toString();
    }

    private static String round(double value) {
        return String.valueOf(Math.round(value * 1000.0) / 1000.0);
    }
}
