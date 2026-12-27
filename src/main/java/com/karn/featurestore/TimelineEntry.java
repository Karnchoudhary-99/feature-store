package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * One observed value on a {@link FeatureTimeline}: what was recorded
 * (or, for a derived feature, computed) at {@code eventTime}, when
 * the next observed value supersedes it, and how long this value
 * stays fresh if nothing newer arrives.
 *
 * <p>The two end instants answer different questions and neither
 * implies the other. {@code nextEventTime} is when serving stops
 * returning this value because a newer one exists — at that instant
 * the newer value already serves, so this entry serves on
 * {@code [eventTime, nextEventTime)}. {@code freshThrough} is the
 * last instant this value is still inside its TTL: serving at
 * exactly {@code freshThrough} still returns it (a value exactly
 * one TTL old is fresh, everywhere in this store), and only after
 * it does the default take over. When the next event lands after
 * {@code freshThrough}, the gap between them is stale time the
 * timeline makes visible instead of papering over; when it lands
 * before, the value was refreshed while still fresh. A null
 * {@code freshThrough} means no TTL ever ages the value out (for a
 * derived feature: no input has a TTL), and a null
 * {@code nextEventTime} means this is the newest observed value.
 *
 * @param eventTime     when the value was recorded; for a derived
 *                      feature, the input change that produced it
 * @param value         the observed value, never a substituted default
 * @param nextEventTime when this value stops serving because a
 *                      newer observed value (raw) or an input
 *                      change (derived) supersedes it, or null
 * @param freshThrough  last instant the value is fresh, or null when
 *                      it never goes stale
 */
public record TimelineEntry(
        Instant eventTime,
        Object value,
        Instant nextEventTime,
        Instant freshThrough) {

    public TimelineEntry {
        Objects.requireNonNull(eventTime, "eventTime");
        Objects.requireNonNull(value, "value");
        if (nextEventTime != null && !nextEventTime.isAfter(eventTime)) {
            throw new IllegalArgumentException(
                    "nextEventTime must be after eventTime, got eventTime="
                            + eventTime + " nextEventTime=" + nextEventTime);
        }
        if (freshThrough != null && freshThrough.isBefore(eventTime)) {
            throw new IllegalArgumentException(
                    "freshThrough must not be before eventTime, got eventTime="
                            + eventTime + " freshThrough=" + freshThrough);
        }
    }

    /** When a newer value or input change supersedes this entry. */
    public Optional<Instant> nextEvent() {
        return Optional.ofNullable(nextEventTime);
    }

    /** Last instant this value is fresh, if it ever goes stale. */
    public Optional<Instant> freshUntil() {
        return Optional.ofNullable(freshThrough);
    }

    /**
     * Whether serving at {@code instant} returns this entry's value:
     * at or after its event, before the next event, and not past
     * {@code freshThrough}. This is the same judgement
     * {@link FeatureStore#asOf} makes, stated per entry so a timeline
     * can be checked against serving instant by instant.
     */
    public boolean servesAt(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return !instant.isBefore(eventTime)
                && (nextEventTime == null || instant.isBefore(nextEventTime))
                && (freshThrough == null || !instant.isAfter(freshThrough));
    }

    /**
     * Stale time between this value ageing out and the next value
     * arriving — zero when the next value lands while this one is
     * still fresh, when there is no next value yet, or when the
     * value never goes stale. This is the outage a freshness
     * snapshot at either end would miss.
     */
    /** One-line human summary, for demos and logs. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append(eventTime).append(" = ").append(value)
                .append(freshThrough == null
                        ? ", never goes stale"
                        : ", fresh through " + freshThrough)
                .append(nextEventTime == null
                        ? ", newest observed"
                        : ", superseded " + nextEventTime);
        if (!staleGapAfter().isZero()) {
            out.append(", stale gap ").append(staleGapAfter())
                    .append(" before the next value");
        }
        return out.toString();
    }

    public Duration staleGapAfter() {
        if (nextEventTime == null || freshThrough == null
                || !nextEventTime.isAfter(freshThrough)) {
            return Duration.ZERO;
        }
        return Duration.between(freshThrough, nextEventTime);
    }
}
