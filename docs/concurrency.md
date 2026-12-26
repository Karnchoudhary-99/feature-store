# Concurrency

`FeatureStore` is thread-safe. One fair read-write lock guards the
whole store, and every public operation is atomic under it.

## The contract

- **Reads run in parallel.** Serving (`online`, `asOf`, `vector`,
  `batchScore`), reports (freshness, distribution, drift), training
  sets, lineage, discovery and the audit log all take the read lock,
  so any number of serving threads proceed at once.
- **Mutations are exclusive.** Registration, view publication,
  deprecation/reactivation, ingestion (single and batch), erasure
  and compaction take the write lock. A reader therefore always sees
  a whole operation: a batch lands all at once or not at all, a
  registration is never half-visible, and the audit sequence is
  gapless however concurrent appends interleave.
- **Check-then-act holds under races.** Eight threads registering
  the same feature name produce exactly one winner and seven
  `IllegalStateException`s; the same for publishing one view version.
  The immutability and append-only rules are not just sequential
  politeness.
- **Writers are not starved.** The lock is fair: once a writer is
  queued, readers that arrive after it wait behind it. A steady
  stream of serving reads cannot postpone ingestion forever. (The
  cost is some read throughput under contention — the right trade
  for a store whose writes feed the reads.)
- **Composition is reentrant.** Public methods build on each other
  (a pinned-view vector resolves through the same assembly path as
  an ad-hoc one; a snapshot capture reads definitions, history and
  audit together) without self-deadlock.

## Snapshots and HTTP

- `StoreSnapshot.capture`, `stats` and `save` run under the read
  lock, so a snapshot taken mid-ingestion still describes one
  instant: definitions, history, deprecations, audit log and the
  closing counts agree, and restore's count verification passes.
  `save` captures and counts under one lock hold, then does its file
  IO after releasing it — the returned stats describe the file
  actually written, and a slow disk never stalls serving.
- The HTTP server dispatches on a thread pool. GET routes take the
  read lock and run in parallel with library serving; POST routes
  take the write lock. Either way a route's several store calls
  describe one instant, never a mix of before and after a concurrent
  ingest.
- Batch ingestion from a `Reader` reads the stream fully before
  taking the write lock, so slow IO never stalls serving; only the
  parse-and-apply phase is exclusive.

## Transformations

Derived transformations run under the read lock, on the serving
thread. They must be **pure, fast functions of their inputs**:

- A transformation that tries to mutate the store (ingest, register,
  erase, …) would need a read-to-write lock upgrade, which can never
  be granted. The store refuses it with `IllegalStateException`
  instead of deadlocking; like any failing transformation, the
  derived value becomes unavailable and vector assembly substitutes
  the declared default, named as defaulted. The refused mutation
  does not land.
- A transformation that blocks (IO, a latch, joining another thread
  that needs the store) blocks the writers queued behind it. Keep
  transformations arithmetic over the input map, as the built-ins in
  `Transformations` are.
- Reading the store from inside a transformation is allowed
  (reentrant read), but the inputs map already carries exactly what
  the feature declared — prefer it, so lineage stays truthful.

## What is not promised

- **No cross-operation transactions.** Two calls are two instants:
  `vector(...)` followed by `freshness(...)` can straddle an ingest.
  Each call is internally consistent; composing a consistent view
  across calls is the caller's job (or use one call that returns
  everything needed, like `batchScore`'s coverage summary).
- **One JVM.** The lock coordinates threads sharing a store object.
  The CLI's load-apply-save cycle is a single process by design;
  two processes writing one snapshot file are last-writer-wins.
