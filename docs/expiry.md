# Expiry forecast

Freshness ([docs/freshness.md](freshness.md)) says where serving
already substitutes defaults. The expiry forecast is its
forward-looking twin: from one instant, over one horizon, which
currently-fresh values stop being fresh if nothing new is ingested —
named while there is still time to fix the pipeline, instead of
after the model starts defaulting.

## Semantics

- **Judged by serving's rules.** An entry is listed exactly when it
  is fresh at the forecast instant and its expiry falls inside the
  horizon. The forecast is built through the same explanation path
  serving uses ([docs/explain.md](explain.md)), so it cannot
  disagree with serving about what is fresh now or when it stops
  being fresh.
- **Half-open horizon.** Expiries are counted in
  `[at, at + horizon)`. A value exactly one TTL old is still fresh,
  so an entry expiring exactly at the horizon end is still fresh at
  that instant and is not counted. That makes `projectedFresh`
  exactly the fresh count a freshness report at the horizon end
  would show — assuming no new ingestion and no future-dated values
  becoming visible meanwhile.
- **Point-in-time.** The forecast judges the values visible at
  `at`. A future-dated refresh already in the store does not rescue
  an expiring entry in the forecast, even though it will when its
  time comes: "what happens if the pipeline stays stopped" must not
  be flattered by data that has not landed.
- **Already defaulted is not expiring.** Stale, missing and
  unavailable entities are counted as `defaulted` and never listed
  — they have nothing left to lose. A fresh value with no TTL never
  expires and is counted apart (`neverExpires`), so a feature can
  be fully fresh with nothing at risk.
- **Derived features name the limiting input.** A derived expiry is
  inherited from its inputs, and each entry names the raw feature
  whose expiry is earliest — followed through chains, so
  `is_high_value` names `spend_7d`, not the intermediate
  `avg_txn_value`. That is the input to refresh first; refreshing
  it moves the derived expiry to the next-limiting input.
- **Population.** Every known entity (one with at least one
  ingested value, of any feature) is judged for every feature —
  the same population as freshness, so the two reports' counts
  reconcile.

## Library

```java
ExpiryForecast forecast = store.expiryForecast(at, Duration.ofDays(7));
forecast.totalExpiring();          // (entity, feature) pairs expiring
forecast.soonestEntries();         // the work list, soonest first
forecast.alerts(0.9);              // projected fresh rate below 90%
store.expiry("txn_count_7d", at, Duration.ofDays(7));   // one feature
store.expiryForecast("churn", 1, at, Duration.ofDays(7)); // pinned view
```

`alerts(minProjectedFreshRate)` is the cron page: features whose
projected fresh rate at the horizon end falls below the floor,
worst first. Exactly at the floor is not alerting; an empty store
alerts on everything above a zero floor, because no coverage
projected is not coverage.

## CLI

```bash
feature-store expiry --store store.jsonl --within-days 7 \
    [--at instant] [--view churn@v1 | --features a,b] \
    [--min-projected-fresh-rate 0.9]
```

Exactly one of `--within-days` / `--within-hours` /
`--within-minutes` is required — the horizon is never defaulted to
a window nobody chose. Exit 1 when any feature's projected fresh
rate is below the threshold; the forecast still prints, so the job
sees who expires and when. A snapshot holds no derived features,
so CLI entries are raw; the library/HTTP forecast names the
limiting input for derived features.

## HTTP

```
GET /expiry?within_days=7&at=<instant>            whole store
GET /expiry?within_days=7&view=churn&version=1    pinned view
GET /expiry/{name}?within_hours=48                one feature
```

Same required-horizon rule, same JSON shape as the CLI: the
roll-up first (`total_expiring`, `earliest_expiry`, `at_risk`),
then one row per feature with fresh/expiring/never-expires/
defaulted counts, the projected fresh count and rate, and the
expiring entries soonest first — each with its entity, limiting
feature, event time, expiry and remaining seconds. Absent facts
are JSON `null`, never omitted.
