# Availability report

Freshness ([docs/freshness.md](freshness.md)) samples one instant;
the expiry forecast ([docs/expiry.md](expiry.md)) looks ahead from
one. The availability report integrates the same judgement over a
whole window `[from, to)`: how much of the window serving would
have served a real value, and where the gaps were. A pipeline that
was down for two days and recovered before the freshness check
looks perfect in a snapshot and shows up here as the outage it
was — this is the report for the incident review and the SLO.

## Semantics

- **Judged by serving's rules, exactly.** Every point of the
  window is classified fresh / stale / missing / unavailable by
  the same classification freshness uses. The bucket can only
  change where a value lands or a TTL runs out, so the window is
  cut at exactly those instants and each stretch is judged once —
  the durations are exact, never sampled or approximated. A value
  exactly one TTL old is fresh at that instant; the stretch after
  its expiry is stale.
- **A partition, not a sample.** Per entity, fresh + stale +
  missing + unavailable is exactly the window length. Per feature
  the durations sum over entities, so `availabilityRate` is the
  share of entity-time serving would have served a real value.
- **Outage gaps.** A gap is a maximal stretch where an entity was
  not fresh, whatever the reason — missing turning stale as a
  late value ages is one gap, because serving defaulted
  throughout. Rows carry the gap count, the longest gap, how many
  entities were covered for the whole window and how many were
  never fresh; per-entity rows are worst first.
- **Derived features inherit their inputs' windows** with the
  freshness precedence (missing, then stale, then unavailable):
  a derived feature is fresh exactly while every input is, and
  time its transformation fails on fresh inputs is `unavailable`,
  kept apart because the fix is code, not data.
- **Point-in-time.** A value counts from its event time, never
  before; a future-dated value does not flatter an earlier
  window. A value ingested before the window carries in and
  expires inside it on schedule.
- **Population.** Every known entity (one with at least one
  ingested value, of any feature) is judged for every feature —
  the same population as freshness, so the reports reconcile. An
  entity with no value for a feature is missing for the whole
  window, not excused from it.

## Library

```java
AvailabilityReport report = store.availability(from, to);
report.meanAvailabilityRate();     // mean across covered features
report.totalGaps();                // outage gaps, all features
report.longestGap();               // worst single gap
report.alerts(0.99);               // below 99% availability, worst first
store.availability("txn_count_7d", from, to);    // one feature
store.availability("churn", 1, from, to);        // pinned view
```

`alerts(minAvailabilityRate)` is the SLO page: features whose
availability over the window fell below the floor, worst first.
Exactly at the floor is not alerting; an empty store alerts on
everything above a zero floor, because no coverage is not
coverage.

## CLI

```bash
feature-store availability --store store.jsonl \
    --from 2026-12-01T00:00:00Z --to 2026-12-15T00:00:00Z \
    [--view churn@v1 | --features a,b] \
    [--min-availability-rate 0.99]
```

Both bounds are required — an availability number without its
window is a rumour. Exit 1 when any feature's availability is
below the threshold; the report still prints, so the job sees the
gaps. A snapshot holds no derived features, so CLI rows are raw;
the library/HTTP report inherits derived windows from inputs.

## HTTP

```
GET /availability?from=<instant>&to=<instant>          whole store
GET /availability?from=…&to=…&view=churn&version=1     pinned view
GET /availability/{name}?from=<instant>&to=<instant>   one feature
```

Same required-window rule, same JSON shape as the CLI: the
roll-up first (`mean_availability_rate`, `total_gaps`,
`longest_gap_seconds`, `gapped`), then one row per feature with
its entity-time partition in seconds and its entities worst
first. Nothing is omitted — a feature with no gaps still renders
`"longest_gap_seconds":0`.
