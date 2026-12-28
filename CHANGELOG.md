# Changelog

## 1.0.0 — 2026-12-28

First complete release of the feature store (project #46, built
2026-12-23 to 2026-12-28). Java 17, no runtime dependencies,
630 JUnit tests, CI green.

### Serving core

- Feature definitions (numeric / categorical / boolean, default,
  TTL, optional declared value domain), an immutable registry,
  type- and domain-checked ingestion into append-only per-entity
  history, online latest-value serving with TTL staleness, and
  point-in-time `asOf` retrieval that never sees the future.
- Feature views: named, versioned, append-only feature sets a
  model pins to (`churn@v1`), with a breaking-change diff.
- Derived features computed at read time from point-in-time
  inputs; a missing/stale input or a bad transformation defaults
  visibly instead of fabricating a value.
- Training-set builder joining labels to point-in-time vectors
  through the serving assembly path (no leakage by construction),
  with CSV/JSONL export keeping defaulted markers.
- Batch scoring of a cohort against a pinned view with a coverage
  summary a job can gate on.

### Ingestion and persistence

- Batch CSV/JSONL ingestion with per-row error reporting; good
  rows land around bad ones for fix-and-replay.
- Snapshot save/load of the whole store as deterministic JSON
  lines: strict all-or-nothing restore, closing-count
  verification, atomic file save; derived transformations are
  re-supplied by name because code does not serialize.
- Entity erasure and retention compaction that keeps
  point-in-time reads at/after the cutoff exactly correct.

### Monitoring and analysis

- Freshness, expiry forecast, and availability (exact fresh-time
  partition over a window) — all judged by the serving rules, so
  the reports cannot disagree with what models were served.
- Distribution statistics and drift (PSI for every type, KS and
  mean/median shift for numeric, total variation for categorical);
  an empty window is insufficient data, never "stable".
- Serving explanation, feature timeline, vector diff, feature
  correlation (Pearson/Spearman over fresh pairs only), and cohort
  search over fresh observed values — defaults are excluded and
  counted, never matched or averaged in.
- Lineage/impact analysis, deprecation lifecycle with a
  retirement checklist, and an audit log that records mutations
  without ever carrying an entity id or a value.

### Surfaces

- Library, a snapshot CLI (JSON out, gate exit codes for cron),
  and an HTTP API on the JDK built-in server — one shared JSON
  shape per report across CLI and HTTP, no second semantics.
- Thread-safe under one fair read-write lock; every operation
  atomic, reads in parallel.
