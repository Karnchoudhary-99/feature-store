# Feature deprecation

Features outlive the models that first used them, and retiring
one is where feature stores usually fail their consumers: the
pipeline stops, a pinned model starts defaulting silently, and
nobody can say when it happened or what to use instead.
Deprecation here is a recorded lifecycle state, not a deletion:

```java
store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
store.deprecate("txn_count_7d", "superseded by the 28-day window",
        "txn_count_28d", Instant.parse("2026-12-20T00:00:00Z"));
```

A deprecation carries the feature, a **required reason**, an
optional **replacement** (null for a plain retirement), and the
instant it was recorded — explicit, like every timestamp in this
store. The replacement must already be registered and still
active: pointing consumers at another retired feature would just
move the problem. Deprecating twice is an error rather than a
silent rewrite of the original reason, and
`store.reactivate(name)` lifts a deprecation that turned out to
be a mistake. Before retiring anything, run
[lineage](lineage.md) — it names the derived features and
published view versions that still depend on the feature.

## What stops, what keeps working

Retirement stops **new dependence** and nothing else:

- **Ingestion is refused** — single writes throw, batch rows are
  reported per line, HTTP ingest is a 400 — always with the
  reason and the replacement in the message, so a pipeline still
  writing the feature hears about it loudly instead of feeding a
  feature nobody should depend on.
- **New view versions naming it are refused**, as are **new
  derived features reading it**. Publish the new version on the
  replacement instead.
- **Everything already published keeps working.** The definition
  and its history stay exactly as they were: pinned view versions
  keep serving, derived features built earlier keep computing,
  training sets, freshness, distribution and drift keep reading
  the history. A model pinned to `churn@v2` does not break
  because the team retired a feature it uses; it breaks only
  when its data ages out, visibly, through the usual TTL
  defaulting.

`store.isDeprecated(name)`, `store.deprecation(name)`,
`store.deprecatedFeatures()` (in the order recorded) and
`store.activeFeatureNames()` expose the state to the library.

## The retirement checklist

Deprecation stops new dependence; `store.deprecatedUsage()`
names the old dependence that remains — every deprecated
feature with the published view versions still depending on it,
directly (`directViews`) or through a derived feature
(`affectedViews`, each naming the view features the impact
arrives through). A deprecated feature with no affected views
is fully retired; the rest are the pinned consumers that still
need it, which is exactly the list to work through before its
history is allowed to age out. The CLI `deprecated` command and
HTTP `GET /deprecated` render the same checklist as JSON
(`still_in_use` per feature); in a snapshot there are no derived
features, so CLI dependence is direct naming only.

## Surfaces

- **CLI:** `deprecate --feature name --reason text
  [--replacement name] --at instant` (`--at` is required, never
  silently "now"), `reactivate --feature name`, and `deprecated`
  for the retirement checklist. The `features`
  list carries `deprecated` and the full `deprecation` object
  (null when active). See [cli.md](cli.md).
- **HTTP:** discovery only — `GET /features` and
  `GET /features/{name}` carry `deprecated` plus the same
  `deprecation` object, and `GET /deprecated` is the retirement
  checklist. There is deliberately no unauthenticated
  route that retires a feature, for the same reason there is no
  HTTP delete: that decision goes through the library or the
  CLI. See [http.md](http.md).
- **Snapshots:** deprecations are `deprecation` lines written
  after the values, in recorded order, with a `deprecated` count
  in the closing line — both only when a feature is actually
  deprecated, so snapshots without retirements keep their exact
  old shape and older snapshots load unchanged. The order is
  load-bearing: views and values that predate a retirement
  restore first, the retirement is applied last, exactly as it
  happened — including replacement chains (`a` → `b`, then `b`
  → `c`), where each replacement was active when it was named.
  See [persistence.md](persistence.md).
