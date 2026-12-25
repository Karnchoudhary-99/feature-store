# Lineage and impact analysis

Before changing, renaming or retiring a feature, the question is
what breaks. A raw feature no view names can still be load-bearing
through a derived feature a model pins, and a derived feature is
only as healthy as the raw pipelines underneath it. `lineage`
answers both directions from the registry alone:

```java
FeatureLineage lineage = store.lineage("txn_count_7d");
lineage.transitiveDependents(); // [avg_txn_value, is_high_value]
lineage.affectedViewIds();      // [churn@v2]
```

## What a lineage carries

Upstream — where the value comes from:

- `directInputs`: the features a derived feature reads, in
  declared order (empty for a raw feature).
- `transitiveInputs`: every feature it ultimately reads, in
  registration order. Registration order is topological here — a
  derived feature can only read features registered before it — so
  dependencies always precede the features built on them, and a
  shared input in a diamond graph appears once.
- `rawInputs`: the ingested subset of that closure — the pipelines
  that must keep landing for this feature to serve a real value
  instead of its default.
- `depth`: 0 for raw, otherwise one more than the deepest input.

Downstream — what a change would touch:

- `directDependents` / `transitiveDependents`: the derived
  features that read this one, directly or ultimately, in
  registration order.
- `directViews`: published view versions naming this feature
  itself.
- `affectedViews`: every published view version that would change
  if this feature changed — those naming it or any transitive
  dependent — each with `viaFeatures`, the view features through
  which the impact arrives, in view order. `affectedViewIds()`
  renders the pins (`churn@v2`) for a change ticket.

## Rules worth knowing

- **Unknown is an error, never an empty lineage.** A typo must not
  read as "nothing depends on it, safe to drop":
  `lineage("nope")` throws `unknown feature 'nope'`, the HTTP route
  answers 404, and the CLI exits 2.
- **Lineage reads no history.** It is a pure function of the
  registry, so ingestion, entity erasure and retention compaction
  cannot rewrite it — the impact answer is the same before and
  after the data moves.
- **Every published version counts**, not just the latest: a model
  may still be pinned to `churn@v1`, so retiring a feature it names
  breaks that model even after v2 dropped it.

## Surfaces

```bash
# HTTP
curl localhost:8080/features/txn_count_7d/lineage

# CLI (snapshot file)
feature-store lineage --store store.jsonl --feature txn_count_7d
```

Both render the same JSON shape (`direct_inputs`,
`transitive_inputs`, `raw_inputs`, `direct_dependents`,
`transitive_dependents`, `direct_views`, `affected_views` with
`via_features`), from one shared renderer so they cannot drift.

One honest limitation: a snapshot holds no derived features —
transformations are code and do not serialize — so the CLI lineage
of a snapshot feature always has empty dependents. The full
derived graph is visible from the library and HTTP, where the
transformations are supplied. The CLI answer is still exact for
what a snapshot can contain: the feature, its depth (0) and the
view versions naming it.
