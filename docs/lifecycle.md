# Data lifecycle: erasure and retention compaction

A feature store holds people's data, so it needs the two ways data
leaves: **erasure** (this entity's data goes, now) and **retention
compaction** (history older than a cutoff goes, without changing
what serving answers). Both are library calls with a CLI twin; there
is deliberately no HTTP route for either — the HTTP layer has no
authentication, and an unauthenticated `DELETE` endpoint would be an
invitation, not a feature.

## Entity erasure — right to be forgotten

```java
ErasureResult result = store.eraseEntity("user-42");
// result.existed(), result.valuesRemoved(), result.featuresAffected()
```

```bash
gradle cli --args="erase --store store.jsonl --entity user-42"
```

- Every stored value for the entity is removed, across all
  features. The entity leaves `entityIds()`, freshness denominators
  shrink, and a snapshot taken afterwards carries no trace of the
  id.
- Serving the erased entity afterwards behaves exactly like serving
  an entity never seen: declared defaults, named as defaulted.
  Derived features over its inputs become unavailable — never
  computed from substitutes.
- Definitions and views are untouched: they describe features, not
  people, and a pinned model keeps its contract.
- **Idempotent.** Erasing an unknown or already-erased entity
  succeeds with `existed=false` and `valuesRemoved=0` (CLI exit 0),
  so a retried erasure request never fails. The report makes the
  no-op visible instead of hiding it.
- Ingesting the same entity id later starts a fresh history.
  Erasure removes the past; it does not ban the id — if a ban is
  required, that is an ingestion policy, enforced before `ingest`.

### One feature only

```java
store.eraseEntityFeature("user-42", "plan");
```

Consent withdrawn for a single signal, or one poisoned feature
scrubbed, without touching the entity's other features. Erasing the
entity's last remaining feature removes the entity entirely, so
entity counts stay honest. A derived feature stores nothing, so
erasing it directly is refused with its inputs named — erase the
inputs and the derived value goes with them.

## Retention compaction

```java
CompactionResult result = store.compact(Instant.parse("2026-12-12T00:00:00Z"));
// result.valuesRemoved(), valuesKept(), historiesCompacted(),
// entitiesAffected(), anchorsKept()
store.compact("location_ping", cutoff);   // one feature only
```

```bash
gradle cli --args="compact --store store.jsonl --before 2026-12-12T00:00:00Z"
```

Per (entity, feature) history, compaction drops values older than
the cutoff **except the newest one before it** — the value the
feature held at the cutoff, kept at its original event time as an
*anchor*. Values at or after the cutoff are never touched. That
anchor rule is the whole safety argument:

- Every point-in-time read **at or after the cutoff** returns
  exactly what it returned before compaction — same value, same
  event time, so TTL staleness is judged from the anchor's real
  event time and freshness does not silently extend.
- Derived features over compacted inputs agree at/after the cutoff,
  because their inputs do.
- No history is emptied: an entity whose values all predate the
  cutoff keeps its newest value and stays known.

What compaction gives up, by design:

- Reads **before the anchor** no longer reconstruct the past; they
  return empty, so vectors default visibly rather than guessing.
- Distribution/drift windows reaching before the cutoff see fewer
  events. Choose a cutoff older than any training window still
  being rebuilt.

Compaction is idempotent (same cutoff again removes nothing) and
monotonic (a later cutoff compacts further; an earlier one cannot
resurrect what is gone). The scoped form compacts one
short-retention feature hard while the rest of the store keeps full
history; its counts cover only that feature. Compacting a derived
feature directly is refused with its inputs named, like erasure.

The CLI `--before` flag is required, never silently "now":
compacting to the wrong cutoff destroys history a training window
may still need, so the cutoff is always the caller's explicit
choice — the same rule `ingest --at` follows.
