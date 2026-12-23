# Transformations: derived features

A derived feature is computed from other features at read time
instead of being ingested: `avg_txn_value = spend_7d / txn_count_7d`,
`is_high_value = avg_txn_value >= 50`, `plan_tier` mapped from
`plan`. It is registered with a normal definition (name, type,
default), the inputs it reads, and a transformation:

```java
store.registerDerived(new DerivedFeature(
        new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
        List.of("spend_7d", "txn_count_7d"),
        Transformations.ratio("spend_7d", "txn_count_7d")));
```

## Rules

- **Inputs must already be registered** (raw or derived). A derived
  feature can build on earlier derived features, and cycles are
  impossible by construction: nothing can read a feature defined
  after it.
- **Derived features cannot be ingested** — directly or by CSV/JSONL
  batch (the row is rejected with the reason). There is no stored
  history to write to, and accepting a write would create a second,
  divergent definition of the value. Ingest the inputs.
- **One definition, both sides.** Online serving resolves every
  input at `now`; a training row resolves every input at the label's
  instant, each under its own TTL. A future input value cannot leak
  into a derived training value, and the derived value a model
  trains on is exactly what serving would have computed then.
- **Freshness is inherited.** The derived definition's own TTL is
  not used; declare TTLs on the raw inputs. The derived value is
  timestamped by the newest input that fed it.
- **Missing or stale input → declared default, named as defaulted.**
  The transformation is not called with substituted defaults:
  computing `0 / 0` and serving the result would fabricate a value
  that looks real. Vector assembly substitutes the derived
  feature's default and lists it in `defaulted()`, in serving and in
  training-set coverage stats alike.
- **A bad transformation defaults, it does not crash serving.** If
  the transformation throws (division by zero, log of a negative, an
  unmapped category with no fallback) or returns a value that does
  not fit the declared type (wrong type, NaN, Infinity), that
  derived feature is unavailable for the read and defaults; the rest
  of the view serves normally.
- Derived features are first-class everywhere else: they can be
  named in a feature view (so a model pins them by view version),
  served by pinned version, and exported in training sets with
  defaulted markers. Names join the same immutable registry — a
  derived feature cannot be redefined, nor later registered as raw.

## Built-in transformations

`Transformations` covers the common shapes; the names handed to a
factory must be listed as the derived feature's inputs (that list is
what the store resolves):

| Factory | Computes | Unavailable when |
| --- | --- | --- |
| `ratio(a, b)` | `a / b` | `b` is zero |
| `difference(a, b)` | `a - b` | — |
| `sum(names)` | sum of inputs | — |
| `product(names)` | product of inputs (interaction terms) | — |
| `log1p(a)` | `log(1 + a)`, compresses heavy tails | `a` negative |
| `clamp(a, min, max)` | winsorizes into `[min, max]` | — |
| `isAtLeast(a, threshold)` | BOOLEAN `a >= threshold` | — |
| `mapCategory(a, mapping, fallback)` | categorical lookup (plan → tier) | unmapped value and `fallback` is `null` |

Anything else is a lambda: `Transformation` is a functional
interface receiving exactly the declared inputs, already resolved
for the same entity at the same instant.

```java
store.registerDerived(new DerivedFeature(
        new FeatureDef("spend_per_active_day", FeatureType.NUMERIC, 0),
        List.of("spend_7d", "active_days_7d"),
        inputs -> (Double) inputs.get("spend_7d")
                / Math.max(1.0, (Double) inputs.get("active_days_7d"))));
```
