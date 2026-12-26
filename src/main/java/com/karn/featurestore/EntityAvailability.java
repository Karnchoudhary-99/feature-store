package com.karn.featurestore;

import java.time.Duration;
import java.util.Objects;

/**
 * How available one feature was for one entity across a window
 * {@code [from, to)}: the time serving would have served a real
 * value ({@code fresh}) against the time it would have substituted
 * the default, split by why — {@code stale} (a value existed but had
 * aged past its TTL), {@code missing} (no value yet at that point in
 * the window) or {@code unavailable} (derived only: inputs fresh but
 * the transformation failed). The four durations always sum to the
 * window length, so the row is a partition of the window, never a
 * sample of it.
 *
 * <p>An <em>outage gap</em> is a maximal stretch of the window where
 * the entity was not fresh, whatever the reason — missing turning
 * stale as a late value ages is one gap, not two, because serving
 * defaulted throughout. {@code gaps} counts those stretches and
 * {@code longestGap} is the worst of them ({@link Duration#ZERO}
 * when the entity was fresh for the whole window).
 *
 * @param entityId    the entity judged
 * @param window      length of the window judged
 * @param fresh       time serving would serve a real value
 * @param stale       time a present value was past its TTL
 * @param missing     time no value existed yet
 * @param unavailable time a derived transformation failed on fresh inputs
 * @param gaps        maximal not-fresh stretches in the window
 * @param longestGap  longest such stretch, zero when fully fresh
 */
public record EntityAvailability(
        String entityId,
        Duration window,
        Duration fresh,
        Duration stale,
        Duration missing,
        Duration unavailable,
        int gaps,
        Duration longestGap) {

    public EntityAvailability {
        Objects.requireNonNull(entityId, "entityId");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        Objects.requireNonNull(window, "window");
        Objects.requireNonNull(fresh, "fresh");
        Objects.requireNonNull(stale, "stale");
        Objects.requireNonNull(missing, "missing");
        Objects.requireNonNull(unavailable, "unavailable");
        Objects.requireNonNull(longestGap, "longestGap");
        if (window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException(
                    "availability window must be positive, got " + window);
        }
        for (Duration part : new Duration[] {fresh, stale, missing, unavailable}) {
            if (part.isNegative() || part.compareTo(window) > 0) {
                throw new IllegalArgumentException(
                        "availability durations for '" + entityId
                                + "' must lie within the window " + window);
            }
        }
        Duration sum = fresh.plus(stale).plus(missing).plus(unavailable);
        if (!sum.equals(window)) {
            throw new IllegalArgumentException(
                    "availability durations for '" + entityId + "' sum to "
                            + sum + ", not the window " + window);
        }
        Duration defaulted = window.minus(fresh);
        if (gaps < 0 || (defaulted.isZero() != (gaps == 0))) {
            throw new IllegalArgumentException(
                    "availability gaps for '" + entityId + "' number " + gaps
                            + " but defaulted time is " + defaulted);
        }
        if (longestGap.isNegative() || longestGap.compareTo(defaulted) > 0
                || (gaps == 0) != longestGap.isZero()) {
            throw new IllegalArgumentException(
                    "longest gap for '" + entityId + "' is " + longestGap
                            + " but defaulted time is " + defaulted
                            + " over " + gaps + " gap(s)");
        }
    }

    /** Time serving would substitute the default: stale + missing + unavailable. */
    public Duration defaulted() {
        return window.minus(fresh);
    }

    /** Fraction of the window serving would serve a real value, 0–1. */
    public double availabilityRate() {
        return ratio(fresh);
    }

    /** Fraction of the window a value existed, fresh or stale. */
    public double presentRate() {
        return ratio(fresh.plus(stale));
    }

    /** Fresh for the whole window — no gap at all. */
    public boolean fullyCovered() {
        return gaps == 0;
    }

    /** Never fresh at any point in the window. */
    public boolean neverFresh() {
        return fresh.isZero();
    }

    private double ratio(Duration part) {
        return (double) part.toNanos() / (double) window.toNanos();
    }
}
