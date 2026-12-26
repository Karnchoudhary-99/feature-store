# Core store

## Concepts

- **Feature definition** (`FeatureDef`): name (`[a-z][a-z0-9_]*`), type
  (`NUMERIC` / `CATEGORICAL` / `BOOLEAN`), a default value that must fit
  the type, and an optional TTL. Numeric values normalize to `double`
  and must be finite; categorical values must be non-blank strings.
- **Registry**: definitions are immutable — registering a name twice
  throws, so a feature can never silently change meaning under a model.
- **History**: one append-only timeline per (entity, feature), keyed by
  event time. Ingestion may arrive out of order; a second value for the
  exact same instant replaces the first.

## The two reads

Both reads walk the same history, which is what makes training/serving
skew structurally impossible rather than merely discouraged.

- `online(entity, feature, now)` — serving. The newest value at or
  before `now`, if its age is within the TTL (exactly one TTL old is
  still fresh). Missing or stale returns empty; `vector(...)`
  substitutes the declared default and names every defaulted entry.
- `asOf(entity, feature, instant)` — training. The value that was true
  at `instant`: newest event at or before it, and only if it was still
  inside the TTL then. Events after `instant` are never visible, so a
  training set built from `asOf` cannot leak the future.
- `latest(entity, feature)` — the newest stored value regardless of
  staleness, for inspection and debugging.

## Rules worth knowing

- Timestamps are explicit everywhere; nothing reads the wall clock.
- Unknown features throw on every path (ingest, read, vector) — a typo
  must fail loudly, not serve a default.
- Unknown entities are not an error: they serve defaults.
- The store is in-memory and thread-safe: serving reads run in
  parallel, mutations are exclusive, every operation is atomic (see
  [concurrency.md](concurrency.md)).
