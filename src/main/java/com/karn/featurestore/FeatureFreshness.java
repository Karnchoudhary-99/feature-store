package com.karn.featurestore;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * How fresh one feature is across every known entity at one instant:
 * the monitoring twin of serving. Serving answers for one entity and
 * substitutes a default when the value is missing or stale; this
 * answers for the whole population, so a pipeline that stopped three
 * days ago shows up as a coverage number instead of silently
 * defaulting every model call.
 *
 * <p>Every known entity (one with at least one ingested value, of any
 * feature) lands in exactly one bucket, judged point-in-time at the
 * report instant — events after it are invisible, exactly as in
 * {@link FeatureStore#asOf}:
 *
 * <ul>
 *   <li><b>fresh</b> — a value exists at or before the instant and is
 *       still inside the TTL (exactly one TTL old is fresh, matching
 *       serving); a feature with no TTL is fresh whenever present.</li>
 *   <li><b>stale</b> — a value exists but is older than the TTL, so
 *       serving would substitute the default.</li>
 *   <li><b>missing</b> — no value at or before the instant (never
 *       ingested for this entity, or only in its future).</li>
 *   <li><b>unavailable</b> — derived features only: every input is
 *       fresh, but the transformation threw or returned a value that
 *       does not fit the declared type, so serving defaults it. Kept
 *       apart from stale/missing because the fix is code, not data.</li>
 * </ul>
 *
 * <p>For a derived feature the buckets are inherited from its inputs,
 * in that precedence: missing if any input is missing, else stale if
 * any input is stale, else unavailable if an input (or its own
 * transformation) is unavailable, else fresh. Its {@code ttl} is
 * reported as declared but does not judge freshness — the inputs'
 * TTLs do, as in serving.
 *
 * <p>Event times and ages describe the <em>effective</em> event per
 * entity: the newest value at or before the instant for a raw
 * feature, and for a derived feature the oldest effective input
 * event — the limiting input, the one whose age decides staleness.
 * Ages are measured back from the report instant; the median and
 * maximum cover entities with a present (fresh or stale) value.
 *
 * @param featureName        the feature this row describes
 * @param derived            whether it is computed from inputs
 * @param ttl                declared TTL, {@code null} if it never
 *                           goes stale (for derived features, the
 *                           inputs' TTLs judge instead)
 * @param entities           known entities judged
 * @param fresh              entities serving would serve a real value
 * @param stale              entities whose value aged past the TTL
 * @param missing            entities with no value at the instant
 * @param unavailable        derived entities whose transformation failed
 * @param newestEventTime    newest effective event, {@code null} if
 *                           no entity has a present value
 * @param oldestEventTime    oldest effective event, {@code null} likewise
 * @param medianAge          median age of present values, {@code null}
 *                           if none present
 * @param maxAge             age of the oldest present value,
 *                           {@code null} if none present
 * @param staleEntityIds     the stale entities, sorted
 * @param missingEntityIds   the missing entities, sorted
 * @param unavailableEntityIds the unavailable entities, sorted
 */
public record FeatureFreshness(
        String featureName,
        boolean derived,
        Duration ttl,
        int entities,
        int fresh,
        int stale,
        int missing,
        int unavailable,
        Instant newestEventTime,
        Instant oldestEventTime,
        Duration medianAge,
        Duration maxAge,
        List<String> staleEntityIds,
        List<String> missingEntityIds,
        List<String> unavailableEntityIds) {

    /** One-word health of a feature at the report instant. */
    public enum Status {
        /** No known entities to judge. */
        EMPTY,
        /** Every entity would be served a real value. */
        FRESH,
        /** Some entities fresh, some defaulted. */
        PARTIAL,
        /** None fresh, but values exist — they all aged out. */
        STALE,
        /** None fresh and nothing present to age out. */
        MISSING,
        /** None fresh; derived transformations are failing. */
        UNAVAILABLE
    }

    public FeatureFreshness {
        Objects.requireNonNull(featureName, "featureName");
        if (featureName.isBlank()) {
            throw new IllegalArgumentException("featureName must not be blank");
        }
        if (entities < 0 || fresh < 0 || stale < 0 || missing < 0 || unavailable < 0) {
            throw new IllegalArgumentException(
                    "freshness counts must not be negative for '" + featureName + "'");
        }
        if (fresh + stale + missing + unavailable != entities) {
            throw new IllegalArgumentException(
                    "freshness buckets for '" + featureName + "' sum to "
                            + (fresh + stale + missing + unavailable)
                            + ", not the " + entities + " entities judged");
        }
        staleEntityIds = checkedIds(staleEntityIds, stale, "stale", featureName);
        missingEntityIds = checkedIds(missingEntityIds, missing, "missing", featureName);
        unavailableEntityIds =
                checkedIds(unavailableEntityIds, unavailable, "unavailable", featureName);
        boolean anyPresent = fresh + stale > 0;
        if (anyPresent != (newestEventTime != null && oldestEventTime != null
                && medianAge != null && maxAge != null)) {
            throw new IllegalArgumentException(
                    "freshness event times/ages for '" + featureName
                            + "' must be present exactly when a value is present");
        }
        if (anyPresent && oldestEventTime.isAfter(newestEventTime)) {
            throw new IllegalArgumentException(
                    "oldest event is after newest event for '" + featureName + "'");
        }
        if (medianAge != null && (medianAge.isNegative() || maxAge.isNegative()
                || medianAge.compareTo(maxAge) > 0)) {
            throw new IllegalArgumentException(
                    "freshness ages for '" + featureName + "' must satisfy 0 <= median <= max");
        }
    }

    private static List<String> checkedIds(
            List<String> ids, int expected, String bucket, String featureName) {
        Objects.requireNonNull(ids, bucket + "EntityIds");
        if (ids.size() != expected) {
            throw new IllegalArgumentException(
                    bucket + " entity ids for '" + featureName + "' number " + ids.size()
                            + ", not the " + expected + " counted");
        }
        return List.copyOf(ids);
    }

    /** Entities with a present (fresh or stale) value. */
    public int present() {
        return fresh + stale;
    }

    /** Entities serving would default: stale, missing or unavailable. */
    public int defaulted() {
        return entities - fresh;
    }

    /**
     * Fraction of entities serving would serve a real value, 0–1.
     * Zero when there are no entities — no coverage is not full
     * coverage, and an alert threshold should trip on it.
     */
    public double freshRate() {
        return entities == 0 ? 0.0 : (double) fresh / entities;
    }

    /** Fraction of entities with any present value, fresh or stale. */
    public double presentRate() {
        return entities == 0 ? 0.0 : (double) present() / entities;
    }

    /** Fraction of entities serving would substitute the default for. */
    public double defaultedRate() {
        return entities == 0 ? 0.0 : (double) defaulted() / entities;
    }

    /** One-word health; see {@link Status}. */
    public Status status() {
        if (entities == 0) {
            return Status.EMPTY;
        }
        if (fresh == entities) {
            return Status.FRESH;
        }
        if (fresh > 0) {
            return Status.PARTIAL;
        }
        if (stale > 0) {
            return Status.STALE;
        }
        if (unavailable > 0) {
            return Status.UNAVAILABLE;
        }
        return Status.MISSING;
    }

    /** One line for logs and dashboards. */
    public String summary() {
        return featureName + ": " + status()
                + " fresh=" + fresh + "/" + entities
                + " (" + Math.round(freshRate() * 100) + "%)"
                + " stale=" + stale + " missing=" + missing
                + (unavailable > 0 ? " unavailable=" + unavailable : "")
                + (newestEventTime != null ? " newest=" + newestEventTime : "");
    }
}
