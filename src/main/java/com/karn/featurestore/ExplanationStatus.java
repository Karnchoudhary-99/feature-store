package com.karn.featurestore;

import java.util.Locale;

/**
 * Why one entry of a served vector holds the value it holds. The
 * statuses are exactly the freshness buckets, judged for one entity
 * instead of a population, so an explanation and a freshness report
 * at the same instant cannot disagree about a feature:
 *
 * <ul>
 *   <li>{@link #FRESH} — a real value was served: recorded at or
 *       before the read instant and still inside its TTL (for a
 *       derived feature, every input fresh and the transformation
 *       produced a value inside its declared type and domain).</li>
 *   <li>{@link #STALE} — a value exists but is older than the TTL
 *       (for a derived feature, at least one input is stale and none
 *       is missing); the declared default was served instead.</li>
 *   <li>{@link #MISSING} — no value at or before the read instant
 *       (never ingested, erased, compacted away, or only recorded in
 *       the future, which point-in-time reads never see; for a
 *       derived feature, at least one input is missing); the
 *       declared default was served instead.</li>
 *   <li>{@link #UNAVAILABLE} — a derived feature whose inputs were
 *       all fresh but whose transformation threw, or returned a
 *       value outside its declared type or domain; the declared
 *       default was served instead. A raw feature is never
 *       unavailable: a stored value was validated at ingest.</li>
 * </ul>
 *
 * Everything but {@link #FRESH} means the entry is a substitute, and
 * the explanation says which kind — "defaulted" alone cannot tell a
 * stopped pipeline (stale) from a never-covered entity (missing)
 * from a broken transformation (unavailable), and each has a
 * different fix.
 */
public enum ExplanationStatus {
    FRESH,
    STALE,
    MISSING,
    UNAVAILABLE;

    /** True when the declared default was served instead of a value. */
    public boolean defaulted() {
        return this != FRESH;
    }

    /** Lowercase wire name for JSON: {@code fresh}, {@code stale}, … */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
