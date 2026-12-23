# feature-store

An ML feature store in Java — project #46 of the portfolio program.
Models are only as good as the features they are served, and the
classic production bug is training/serving skew: the value a model
trains on is not the value it would have seen at prediction time.
This store keeps one definition per feature and serves both sides
from it: an online store for low-latency serving (latest value,
with TTL staleness checks) and point-in-time-correct historical
retrieval for training (the value as of any past instant, never a
future one).

> **Status:** in progress (started 2026-12-23). Java 17, no runtime
> dependencies.

## Roadmap

- [x] Core: feature definitions (numeric / categorical / boolean,
      default value, TTL), a registry that rejects redefinition,
      ingestion with type validation, online latest-value serving
      with staleness, point-in-time historical lookup, and feature
      vector assembly with defaults for missing/stale values
- [x] Feature views: named, versioned, ordered feature sets a model
      pins to (`churn@v1`); append-only versions, pinned serving and
      point-in-time training rows through one assembly path, and a
      version diff that flags breaking changes (anything but a pure
      append)
- [x] Batch ingestion from CSV/JSONL with per-row error reporting:
      header/key validation, values coerced against the registered
      type, good rows land even when neighbours are bad, and every
      rejected row is reported with its line number for fix-and-replay
- [ ] Offline export: training-set builder joining labels to
      point-in-time features (no leakage by construction)
- [ ] Transformations: derived features computed from raw ones
- [ ] HTTP serving API + demo
- [ ] Persistence: snapshot save/load of the whole store
- [ ] Freshness monitoring: per-feature staleness/coverage report

## Quick start

```bash
gradle test   # 39 tests: registry, TTL, point-in-time, vectors, views, batch
gradle run    # demo: training row vs served vector, pinned churn@v1 vs v2,
              # CSV backfill with a reported bad row
```

Core semantics (definitions, TTL boundary, leakage rule) are in
[docs/core.md](docs/core.md); view versioning and the breaking-change
rule are in [docs/views.md](docs/views.md); batch formats and
partial-failure semantics are in [docs/batch.md](docs/batch.md), with
sample files in [examples/](examples/).

## Design notes

- One definition, both sides: online serving and historical
  retrieval read the same append-only history, so skew has nowhere
  to hide.
- Timestamps are explicit everywhere (`Instant`); nothing reads the
  wall clock behind your back, which keeps tests deterministic.
- A model pins a view version (`churn@v1`), not a feature list it
  hopes stays put: versions are append-only, and the diff between
  versions says plainly whether adopting the new one breaks a
  positional consumer.
- Batch loads are not all-or-nothing: one bad row in a backfill is
  reported by line number, not allowed to lose the other 99,999.
- Missing or stale is a first-class answer, not an exception:
  vector assembly substitutes the feature's declared default and
  reports which entries were defaulted.
