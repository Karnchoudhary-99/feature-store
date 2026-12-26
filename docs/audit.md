# Audit history

"Who changed this, and when did the store get this shape?" The audit
log answers the version of that question this store can prove: every
successful mutation, in the order it happened, with the detail that
makes the entry useful later.

## Library

```java
List<AuditEvent> log = store.auditLog();               // oldest first
store.auditLog(AuditAction.FEATURE_DEPRECATED);        // one kind
store.auditLogFor("txn_count_7d");                     // one subject
store.auditLogFor("churn@v2");                         // ...or a pinned view
store.auditSince(lastSeenSequence);                    // the polling read
store.lastAuditSequence();                             // 0 when nothing yet
```

An `AuditEvent` is `sequence`, `action`, `subject`, `detail`.
Sequences start at 1 and are gapless for the life of the store,
including across a snapshot save/restore. Ordering is by sequence,
not by clock — the store never reads the wall clock, so an event
claims "this happened after that", never a time it cannot prove.
Where the operation carries its own instant (a value's event time, a
deprecation's decision time, a compaction cutoff), that instant is
in the detail.

## What is recorded

| Action | Subject | Detail |
|---|---|---|
| `FEATURE_REGISTERED` | feature | type, default, TTL, declared domain |
| `DERIVED_FEATURE_REGISTERED` | feature | definition detail + inputs |
| `VIEW_PUBLISHED` | `churn@v2` | the feature list, in order |
| `FEATURE_DEPRECATED` | feature | decision instant, replacement, reason |
| `FEATURE_REACTIVATED` | feature | the lifted deprecation's instant and reason |
| `VALUE_INGESTED` | feature | the value's event time |
| `BATCH_INGESTED` | — | format, total / ingested / rejected rows |
| `ENTITY_ERASED` | — | existed, values removed, features affected |
| `ENTITY_FEATURE_ERASED` | feature | existed, values removed |
| `HISTORY_COMPACTED` | feature or — | cutoff, removed / kept / anchors |

## Rules

- **Successful mutations only.** Reads record nothing, and neither
  do refused operations — a rejected registration or ingestion
  changed no state, so it writes no history. Batch ingestion is the
  exception that proves the rule: the batch as a whole landed, so
  its one summary event counts the rejected rows alongside the
  landed ones. A batch that never starts (a bad CSV header) records
  nothing.
- **One event per batch, not per row.** A 100,000-row backfill is
  one line of history with its counts, not 100,000 lines. Single
  ingests record individually.
- **No entity ids, no values, ever.** The log explains the store's
  shape and lifecycle; it is not a second copy of the data. An
  erasure records that it happened and how much it removed — never
  whose. A right-to-be-forgotten path that kept the entity id in its
  own audit log would not have forgotten anything, and a snapshot
  taken after an erasure still carries no trace of the entity.
- **Idempotent operations still record.** A retried erasure that
  finds nothing and a compaction that removes nothing are operations
  performed, and the log says so (`existed=false`,
  `values_removed=0`) instead of leaving a silent gap a reader
  would have to guess at.
- **Snapshots carry the log verbatim.** Audit lines follow the
  deprecations in the snapshot file, with a closing `audit` count;
  restoring replays the store without writing fresh events, then
  installs the original log, so sequences continue instead of
  restarting at 1 and colliding with history. A snapshot from
  before audit lines existed loads with an empty log. A gap in the
  sequence, an unknown action, or a closing count that disagrees
  refuses the restore — a log with a hole in it is not history.
  See [persistence.md](persistence.md).

## CLI and HTTP

```bash
feature-store audit --store store.jsonl [--action feature-deprecated]
    [--subject plan|churn@v1] [--since 12] [--limit 5]
curl "$BASE/audit?action=batch-ingested&limit=5"
```

Filters combine (AND); `--limit` keeps the newest events. Action
names parse case- and hyphen-insensitively, and an unknown action is
an error listing the valid names — never an empty list that reads
as "nothing happened". Both surfaces render the one shared JSON
shape, leading with `count` and `last_sequence` so a polling
consumer can store the sequence and ask for `since` it next time.
Over HTTP the log is read-only: there is no route that writes,
trims or clears history.
