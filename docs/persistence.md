# Persistence: snapshot save/load

The store is in-memory; a snapshot is how it survives a restart.
`StoreSnapshot` captures the **whole** store — feature definitions,
derived definitions, every published view version, and the full
per-entity history — as one flat JSON object per line, the same shape
batch ingestion already speaks. No runtime dependency, diffable,
greppable, streamable. A checked-in example lives in
[`examples/snapshot.jsonl`](../examples/snapshot.jsonl) and is loaded
by a test, so the documentation cannot drift from the format.

```java
SnapshotStats written = StoreSnapshot.save(store, Path.of("store.snapshot.jsonl"));
FeatureStore back = StoreSnapshot.load(Path.of("store.snapshot.jsonl"), Map.of(
        "avg_txn_value", Transformations.ratio("spend_7d", "txn_count_7d")));
```

`capture`/`restore` do the same over a `String` for tests and
embedding.

## Format (version 1)

```jsonl
{"kind":"header","format":"feature-store-snapshot","version":1}
{"kind":"feature","name":"plan","type":"CATEGORICAL","default":"free","ttl":null}
{"kind":"derived","name":"avg_txn_value","type":"NUMERIC","default":0,"ttl":null,"inputs":"spend_7d,txn_count_7d"}
{"kind":"view","name":"churn","version":1,"features":"plan,is_active","description":"…"}
{"kind":"value","entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-11T00:00:00Z"}
{"kind":"audit","sequence":1,"action":"FEATURE_REGISTERED","subject":"plan","detail":"type=CATEGORICAL default=free ttl=none"}
{"kind":"end","features":1,"derived":1,"views":1,"values":1,"entities":1,"audit":1}
```

- Definitions in registration order (a derived feature's inputs are
  always defined before it), views in publication order, values
  sorted by entity, feature, and event time. Capturing the same store
  twice — or capturing a restored store — produces byte-identical
  output.
- `ttl` is an ISO-8601 duration (`PT168H` for seven days) or `null`
  for a feature that never goes stale.
- The closing `end` line carries the counts. Restore verifies them
  against the body, so a truncated or hand-edited file is caught
  instead of silently restoring half a store.
- Deprecations and the audit log ride along after the values (the
  closing line gains `deprecated` / `audit` counts only when they
  are present, so older snapshots load unchanged). The audit log is
  restored verbatim — replay writes no fresh events — so sequences
  continue across a restart; a gap in the sequence refuses the
  restore. See [audit.md](audit.md) and
  [deprecation.md](deprecation.md).

## Restore is strict, and all-or-nothing

The new store is built on the side and only returned whole. Every
rejection names its 1-based line number: wrong or missing header,
unsupported version, unknown line kind, extra/missing fields,
sections out of order, a value for an unknown or derived feature, a
value that does not fit the registered type, a duplicate value at one
instant, content after the `end` line, a missing `end` line.

## Derived features: code does not serialize

A derived feature's transformation is code — often a lambda — so the
snapshot records the definition and its inputs, and restore asks the
caller to supply the transformations again **by name**. A missing one
is refused, naming the feature; a transformation supplied for a
feature the snapshot does not declare is refused too (a typo, most
likely). Nothing is invented and no derived feature is silently
dropped. Snapshots without derived features restore with no map.

## Saving is atomic

`save` writes a sibling temp file and moves it over the target
(atomically where the filesystem allows), creating parent
directories. A crash mid-save leaves the previous snapshot intact
instead of a truncated one, and no temp file is left behind.
