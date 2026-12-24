# Distribution statistics and drift

Freshness answers "is the feature still arriving?". Drift answers
the next question: "does it still look like itself?" A feature can
be perfectly fresh and quietly wrong — an upstream unit change, a
new user cohort, a plan rename — and the model degrades before
anyone connects the two. The distribution report describes what a
feature's observed values looked like over a window; the drift
report compares two windows so a shifting feature is visible
before the model does.

```java
DriftReport report = store.drift(
        baselineFrom, baselineTo, currentFrom, currentTo);
System.out.println(report.summary());
report.alerts(FeatureDrift.MODERATE_PSI).forEach(row ->
        System.out.println("ALERT " + row.summary()));
```

## Windows and observations

A window is `[from, to)` — start inclusive, end exclusive — so
adjacent windows tile without double-counting the boundary
instant. An *observation* is one ingested value whose event time
falls in the window. Defaults are never observations: a missing
or stale value contributes nothing, exactly as it contributes
nothing real to a served vector.

A derived feature is never ingested, so it is sampled at each
distinct instant inside the window when one of its transitive raw
inputs was updated for an entity, resolved point-in-time at that
instant under the inputs' TTLs — the value serving would have
computed just after that update. An update instant where the
derived value cannot be computed (an input missing or stale, or
the transformation failing) counts as `unavailable` rather than
being silently dropped, so a broken derivation cannot flatter its
own distribution by only reporting the instants that worked. A
window with no input update observes nothing for a derived
feature, even if a value was being served throughout: this is an
event distribution, not a population snapshot.

Each row also carries `entities` (distinct contributors),
`knownEntities` (entities with any ingested value before the
window ends) and their ratio, `coverage` — so "the feature
shifted" can be told apart from "the feature stopped arriving
for half the population". An entity first seen after the window
is not counted against it.

Per type:

- **Numeric** — min, max, mean, population standard deviation
  (the window is the population being described, not a sample of
  it), median, p25, p75, p90. Quantiles use linear interpolation
  between closest ranks (the common "type 7" definition).
- **Categorical / boolean** — per-category counts and shares,
  most frequent first (boolean categories are `"true"` /
  `"false"`), distinct count, top category and its share.

## Drift scores

The headline score is the Population Stability Index (PSI), the
standard drift measure, computed for every type. Numeric features
are binned on the baseline's deciles — edges de-duplicated, so
tied values collapse bins instead of inventing empty ones; a
constant baseline keeps its single value as the one edge, so any
movement off it reads as the large shift it is. Categorical and
boolean features are binned on the union of categories seen on
either side. PSI sums `(actual - expected) * ln(actual /
expected)` over bins, each share floored at 0.0001 so an
appearing or vanishing bin is large but finite.

| PSI | Status | Reading |
| --- | --- | --- |
| below 0.1 | `STABLE` | the feature looks like itself |
| 0.1 to below 0.25 | `MODERATE` | movement worth watching |
| 0.25 and above | `SIGNIFICANT` | the feature has shifted |
| — | `INSUFFICIENT_DATA` | either window observed nothing |

Type-specific detail rides alongside PSI:

- **Numeric** — the two-sample Kolmogorov–Smirnov statistic (the
  largest gap between the empirical CDFs, 0–1), mean and median
  shift (current minus baseline), and the mean shift
  standardised by the pooled standard deviation. The
  standardised shift is `null` when both windows are constant
  but at different values, where the ratio is undefined and the
  raw shift says it plainly.
- **Categorical / boolean** — total variation distance (half
  the summed absolute share movement, 0–1), categories that
  appeared (`newCategories`) or disappeared
  (`disappearedCategories`), and the category whose share moved
  most, with its signed shift.

The two windows may overlap or be in either order — baseline
versus last week, training period versus production, this deploy
versus the previous one. Framing the comparison is the caller's;
each window must itself satisfy `from < to`.

## Report shapes

```java
store.distribution("txn_count_7d", from, to)        // one feature
store.distribution(from, to)                        // every feature
store.distribution(List.of("plan", "avg_txn_value"), from, to)
store.distribution("churn", 1, from, to)            // exactly churn@v1

store.drift("plan", baseFrom, baseTo, curFrom, curTo)
store.drift(baseFrom, baseTo, curFrom, curTo)
store.drift("churn", 1, baseFrom, baseTo, curFrom, curTo)
```

Scoping to a pinned view answers the deployed model's question —
"of the features this model actually reads, which have shifted?"
— and an unpublished version throws rather than reporting some
other feature set. Roll-ups on the drift report: `worstFirst()`
(insufficient-data rows first, then highest PSI), `drifted()`
(moderate or significant), `insufficientData()`,
`alerts(minPsi)`, `healthy(minPsi)`. On the distribution report:
`emptyFeatures()` names rows with no observation in the window.

Two deliberate choices, mirroring freshness:

- **Empty is not stable.** An empty window on either side is
  `INSUFFICIENT_DATA` with every metric `null`, and it alerts at
  any threshold. A monitor that reads "stable" over an empty
  window is how a dead pipeline hides behind a green dashboard.
- **One observation path.** Drift reuses the exact samples
  behind the two distributions it compares, so the scores can
  never disagree with the rows printed beside them.

## Over HTTP

`GET /distribution?from=…&to=…` returns every feature's
distribution as JSON, `GET /distribution/{name}` one feature,
and `?view=churn&version=1` scopes to a pinned view (omit
`version` for the latest, named in the response).
`GET /drift?baseline_from=…&baseline_to=…&current_from=…&current_to=…`
and `GET /drift/{name}` do the same for drift, with `drifted`
and `insufficient_data` name lists on the report. Window bounds
are required — never guessed — and accept an ISO-8601 instant or
epoch seconds. See [http.md](http.md).
