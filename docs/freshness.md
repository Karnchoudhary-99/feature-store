# Freshness monitoring

Serving substitutes a feature's declared default when its value is
missing or stale, and names the defaulted entries in the vector.
That is the right behaviour for one model call — and a silent
failure for a pipeline: if ingestion stopped three days ago, every
call defaults and nothing complains. The freshness report is the
population view of the same rules: per feature, across every known
entity, how many would be served a real value right now, and why
the rest would not.

```java
FreshnessReport report = store.freshness(Instant.now());
System.out.println(report.summary());
report.alerts(0.9).forEach(row ->
        System.out.println("ALERT " + row.summary()));
```

## Buckets

Every known entity (one with at least one ingested value, of any
feature) lands in exactly one bucket per feature, judged
point-in-time at the report instant:

| Bucket | Meaning | Fix |
| --- | --- | --- |
| `fresh` | a value exists at or before the instant and is inside the TTL (exactly one TTL old is fresh, matching serving; no TTL = fresh whenever present) | — |
| `stale` | a value exists but aged past the TTL | the pipeline is behind or stopped |
| `missing` | no value at or before the instant (never ingested, or only in the future) | the pipeline never covered this entity |
| `unavailable` | derived only: inputs fresh, but the transformation threw or returned a value outside the declared type | code, not data |

The buckets cannot disagree with serving: `fresh` is exactly the
set of entities `asOf` would serve a real value for at that
instant. Each row also carries the stale/missing/unavailable
entity ids (sorted), so an alert can name who is affected.

## Derived features

A derived feature inherits its inputs' buckets, in precedence
order: **missing** if any input is missing, else **stale** if any
input is stale, else **unavailable** if an input or its own
transformation is unavailable, else **fresh**. Its declared TTL
does not judge freshness — the inputs' TTLs do, exactly as in
serving. Event times and ages describe the *effective* event per
entity: the newest value at or before the instant for a raw
feature, and for a derived feature the oldest effective input
event — the limiting input, the one whose age decides staleness.

## Report shapes

```java
store.freshness(at)                      // every feature, registration order
store.freshness("txn_count_7d", at)      // one feature
store.freshness(List.of("plan", "avg_txn_value"), at)
store.freshness("churn", 1, at)          // exactly churn@v1, view order
store.freshness(view, at)                // a view object
```

Scoping to a pinned view answers the deployed model's question —
"of the features this model actually reads, what is defaulting?" —
and an unpublished version throws rather than reporting some other
feature set. Roll-ups on the report: `worstFirst()`,
`alerts(minFreshRate)` (strictly below the threshold, worst
first), `healthy(minFreshRate)`, `fullyFresh()`,
`meanFreshRate()`, `staleFeatures()`, `missingFeatures()`.
Per row: `freshRate()`, `presentRate()`, `defaultedRate()`,
`status()` (`EMPTY` / `FRESH` / `PARTIAL` / `STALE` / `MISSING` /
`UNAVAILABLE`), `newestEventTime` / `oldestEventTime`,
`medianAge` / `maxAge` over present values.

Two deliberate choices:

- **Point-in-time.** The report judges the instant given, future
  values are invisible, so a report for a past incident rebuilds
  exactly ("was it already stale when the model started
  defaulting?") and tomorrow's backfill cannot flatter yesterday.
- **Empty is not covered.** With no known entities every rate is
  0 and any positive alert threshold trips. A monitor that reads
  "100% fresh" over zero entities is how outages hide.

## Over HTTP

`GET /freshness?at=…` returns the whole report as JSON,
`GET /freshness/{name}?at=…` one feature, and
`GET /freshness?view=churn&version=1&at=…` scopes to a pinned
view (omit `version` for the latest, named in the response).
`at` defaults to now. See [http.md](http.md).
