package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The observed history of one feature for one entity, oldest first:
 * every value serving could ever have returned, with the instants
 * each one served between. Where {@link FeatureExplanation} says
 * why a vector held what it held at one instant, a timeline shows
 * the whole sequence — refreshes, value changes and the stale gaps
 * between an ageing-out and the next arrival — without opening a
 * snapshot file.
 *
 * <p>Only observed values appear. A default is never an entry: a
 * stretch with no entry serving is exactly the stretch serving
 * substituted the default, and inventing entries for it would make
 * substitutes look like data. An unknown entity therefore has an
 * empty timeline, exactly as it serves fully defaulted; an unknown
 * feature is an error at the store, never an empty timeline that
 * reads as "no data".
 *
 * <p>{@code from} / {@code to} bound the event times included,
 * {@code [from, to)}; either may be null for unbounded. The window
 * selects entries by event time, so an entry that started serving
 * before {@code from} is not repeated inside the window — its
 * {@code nextEventTime} on the previous timeline is where that
 * belongs. When a limit keeps only the newest entries,
 * {@code totalMatching} still counts every entry the window
 * matched, so truncation is stated, never silent.
 *
 * @param entityId      the entity whose history this is
 * @param feature       the feature name
 * @param derived       whether the feature is computed from inputs
 * @param deprecated    whether the feature is retired (its history
 *                      still reads; retirement stops new data)
 * @param from          window start on event time, inclusive, or null
 * @param to            window end on event time, exclusive, or null
 * @param totalMatching entries matching the window before any limit
 * @param entries       entries kept, oldest first
 */
public record FeatureTimeline(
        String entityId,
        String feature,
        boolean derived,
        boolean deprecated,
        Instant from,
        Instant to,
        int totalMatching,
        List<TimelineEntry> entries) {

    public FeatureTimeline {
        Objects.requireNonNull(entityId, "entityId");
        if (entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        Objects.requireNonNull(feature, "feature");
        if (from != null && to != null && !to.isAfter(from)) {
            throw new IllegalArgumentException(
                    "timeline window must satisfy from < to, got ["
                            + from + ", " + to + ")");
        }
        Objects.requireNonNull(entries, "entries");
        entries = List.copyOf(entries);
        if (totalMatching < entries.size()) {
            throw new IllegalArgumentException(
                    "totalMatching " + totalMatching + " is less than the "
                            + entries.size() + " entries kept");
        }
        Instant previous = null;
        for (TimelineEntry entry : entries) {
            if (previous != null && !entry.eventTime().isAfter(previous)) {
                throw new IllegalArgumentException(
                        "timeline entries must be strictly increasing in "
                                + "event time, got " + previous + " then "
                                + entry.eventTime());
            }
            if (from != null && entry.eventTime().isBefore(from)) {
                throw new IllegalArgumentException(
                        "timeline entry at " + entry.eventTime()
                                + " is before the window start " + from);
            }
            if (to != null && !entry.eventTime().isBefore(to)) {
                throw new IllegalArgumentException(
                        "timeline entry at " + entry.eventTime()
                                + " is not before the window end " + to);
            }
            previous = entry.eventTime();
        }
    }

    /** Whether a limit dropped older matching entries. */
    public boolean truncated() {
        return totalMatching > entries.size();
    }

    /** The oldest entry kept, if any. */
    public Optional<TimelineEntry> first() {
        return entries.isEmpty() ? Optional.empty() : Optional.of(entries.get(0));
    }

    /** The newest entry kept, if any. */
    public Optional<TimelineEntry> latest() {
        return entries.isEmpty()
                ? Optional.empty()
                : Optional.of(entries.get(entries.size() - 1));
    }

    /**
     * The entry serving at {@code instant}, judged by
     * {@link TimelineEntry#servesAt} — empty when serving would
     * substitute the default then, or when the serving entry fell
     * outside this timeline's window/limit.
     */
    public Optional<TimelineEntry> servingAt(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return entries.stream().filter(entry -> entry.servesAt(instant)).findFirst();
    }

    /**
     * Total stale-gap time between consecutive kept entries: the
     * sum of {@link TimelineEntry#staleGapAfter} over the timeline.
     * Gaps before the first kept entry or after the last one are
     * not counted — the timeline does not claim time it did not
     * observe.
     */
    /** Header plus one line per entry, for demos and logs. */
    public String summary() {
        StringBuilder out = new StringBuilder()
                .append("timeline ").append(entityId).append('/').append(feature)
                .append(derived ? " (derived)" : "")
                .append(deprecated ? " (deprecated)" : "")
                .append(": ").append(entries.size()).append(" of ")
                .append(totalMatching).append(" observed value(s)")
                .append(truncated() ? ", truncated to the newest" : "")
                .append(", total stale gap ").append(totalStaleGap());
        for (TimelineEntry entry : entries) {
            out.append('\n').append("  ").append(entry.summary());
        }
        return out.toString();
    }

    public Duration totalStaleGap() {
        Duration total = Duration.ZERO;
        for (TimelineEntry entry : entries) {
            total = total.plus(entry.staleGapAfter());
        }
        return total;
    }
}
