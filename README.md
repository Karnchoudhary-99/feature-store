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

> **Status:** complete (2026-12-23 to 2026-12-28). Java 17, no runtime
> dependencies. 630 JUnit tests, CI green; see [CHANGELOG.md](CHANGELOG.md).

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
- [x] Offline export: training-set builder joining labels to
      point-in-time features through the serving assembly path (no
      leakage by construction), pinned to a view version, with
      per-feature defaulted/coverage stats and CSV/JSONL export that
      keeps the defaulted markers
- [x] Transformations: derived features computed from raw ones at
      read time (ratio/difference/sum/product/log1p/clamp/threshold/
      category-map built in, lambdas for the rest), inputs resolved
      point-in-time so training cannot leak, missing/stale input or
      a bad transformation defaults visibly instead of fabricating
      a value, and derived features feed views, training sets and
      further derived features
- [x] HTTP serving API + demo: JDK built-in server, no runtime
      dependencies — health, feature/view discovery, pinned-view and
      ad-hoc vector serving (point-in-time via `at`, defaulted
      entries named), single-row and batch (JSONL/CSV) ingestion
      with per-row errors, one JSON error shape throughout
- [x] Persistence: snapshot save/load of the whole store as
      deterministic JSON lines (definitions, derived definitions,
      view versions, full history), strict all-or-nothing restore
      with line-numbered rejections and closing-count verification,
      atomic file save; derived transformations are re-supplied by
      name on restore because code does not serialize
- [x] Freshness monitoring: per-feature staleness/coverage report
      across every known entity, point-in-time (fresh / stale /
      missing / unavailable buckets that agree with serving by
      construction, derived features inheriting their inputs'),
      scoped to a pinned view or the whole store, with alert
      thresholds, over the library and HTTP
- [x] Distribution statistics and drift: per-feature numeric
      summaries (mean/stdDev/quantiles) and categorical shares over
      an event window `[from, to)` — derived features sampled at
      input-update instants, unavailable instants counted — compared
      between two windows with PSI for every type, KS and mean/median
      shift for numeric, total variation and category movement for
      categorical/boolean; an empty window is insufficient data,
      never "stable", over the library and HTTP
- [x] CLI over a snapshot file: init, register, publish views,
      ingest (single + CSV/JSONL batch), serve pinned/ad-hoc vectors
      point-in-time and report freshness from the shell, JSON out,
      exit 1 for batch rejects and freshness alerts, so the store is
      usable without writing Java
- [x] Data lifecycle: entity erasure (right to be forgotten,
      whole-entity or one feature, idempotent — a retried erasure
      reports `existed=false` instead of failing) and retention
      compaction — drop history older than a cutoff while keeping
      the value each feature held at the cutoff at its original
      event time, so point-in-time reads and TTL staleness at/after
      the cutoff stay exactly correct; library + CLI, deliberately
      no unauthenticated HTTP delete
- [x] Value validation: a definition can declare its value domain
      (numeric range or categorical allowed set, default must satisfy
      it) and every entry point enforces it — single ingest rejects
      and records nothing, batch rows are reported per line, a
      derived result outside its domain defaults visibly, snapshots
      carry the domain (pre-constraint snapshots load unchanged), and
      CLI (`--min`/`--max`/`--allowed`) and HTTP discovery expose it
- [x] Training-set export, distribution and drift from the CLI,
      completing the shell surface the library and HTTP layers
      already expose: labels CSV/JSONL joined point-in-time to a
      pinned view (all-or-nothing — a bad label row refuses the
      whole export, label typing pinnable so `007` the class is
      never guessed into 7), atomic no-overwrite output with a JSON
      defaulted summary, and drift with a `--min-psi` cron alert
      where insufficient data always alerts

- [x] Feature deprecation lifecycle: retiring a feature records
      the reason, the replacement to move to and when — ingestion
      and new view versions or derived features building on it
      are refused with that reason, while the definition, its
      history and every already-published view keep serving their
      pinned consumers; reactivation undoes a mistaken retirement;
      library, CLI (`deprecate`/`reactivate`), HTTP discovery and
      snapshots (deprecation lines after the values, applied last
      on restore, old snapshots unchanged); a retirement
      checklist (`deprecatedUsage`, CLI `deprecated`, HTTP
      `GET /deprecated`) names the published view versions still
      depending on each deprecated feature, directly or through
      a derived feature
- [x] Lineage and impact analysis: what a feature reads (direct,
      transitive and raw inputs, depth) and what a change to it
      would touch (direct/transitive dependents, direct and
      affected published view versions with the features the
      impact arrives through) — a raw feature no view names can
      still be load-bearing through a derived feature; unknown
      features are an error, never an empty lineage that reads as
      safe to drop; library, HTTP (`/features/{name}/lineage`)
      and CLI, one shared JSON shape
- [x] Batch scoring: score a whole cohort against a pinned view at
      one instant through the identical assembly path as single
      serving, rows in cohort order, coverage summary first
      (fully-observed rows/rate, per-feature defaulted counts) so a
      job can refuse to predict on substitutes; the batch is
      validated whole before any row is scored (duplicate/blank
      entities, unknown features and unpublished pins refuse the
      run), unknown entities score as fully defaulted rows; library,
      CLI (`batch-score`, `--entities-file`, coverage gate exit 1)
      and HTTP (`POST /batch-score`, entity-list body), one shared
      JSON shape
- [x] Audit history: every successful mutation recorded oldest
      first with a gapless sequence — registration, view
      publication, deprecation/reactivation, ingestion (one summary
      event per batch, rejected rows counted), erasure and
      compaction — while reads and refused operations record
      nothing and no event ever carries an entity id or a value, so
      an erasure proves itself without remembering who was erased;
      snapshots carry the log verbatim (sequences continue across a
      restart, pre-audit snapshots load with an empty log), and the
      same action/subject/since/limit filters serve the library,
      CLI (`audit`) and HTTP (`GET /audit`, read-only) over one
      shared JSON shape
- [x] Concurrency: the store is thread-safe under one fair
      read-write lock — serving/reporting reads run in parallel,
      mutations are exclusive, and every operation is atomic (a
      batch is never observed half-landed, racing registrations
      produce exactly one winner, the audit sequence stays gapless,
      a snapshot captured mid-ingestion still restores cleanly);
      HTTP GET routes read in parallel and POST routes write
      exclusively, batch `Reader` IO happens before the lock, and a
      derived transformation that tries to mutate the store is
      refused instead of deadlocking on a lock upgrade
- [x] Serving explanation: why a vector holds what it holds, entry
      by entry — fresh / stale / missing / unavailable (the freshness
      buckets judged for one entity, so the two cannot disagree),
      the event, age, TTL and expiry behind each entry, a future-only
      value proven to exist without being shown, a deprecated entry
      flagged while still serving, and a derived entry carrying its
      inputs' explanations recursively so the culprit input is
      named; the explanation's vector is identical to the served
      vector, over the library, CLI (`explain`,
      `--require-fully-observed` gate exit 1) and HTTP
      (`/entities/{id}/explain`, `/entities/{id}/views/{name}/explain`),
      one shared JSON shape
- [x] Expiry forecast: freshness's forward-looking twin — which
      currently-fresh values stop being fresh inside a horizon if
      nothing new is ingested, soonest first, with the projected
      fresh rate at the horizon end (half-open horizon, so the
      projection agrees with freshness then) and, for a derived
      feature, the limiting raw input to refresh first, named
      through chains; already-defaulted entities are counted, never
      listed, a future-dated refresh does not flatter the forecast,
      and no-TTL values never expire; library, CLI (`expiry`,
      required `--within-*` horizon, `--min-projected-fresh-rate`
      gate exit 1) and HTTP (`GET /expiry`, `/expiry/{name}`), one
      shared JSON shape

- [x] Availability report: freshness integrated over a window
      `[from, to)` instead of sampled at one instant — per feature
      and entity, the exact fresh/stale/missing/unavailable
      entity-time partition (cut at event and expiry instants,
      never sampled), outage gaps (missing turning stale is one
      gap, because serving defaulted throughout), longest gap,
      fully-covered and never-fresh counts, derived features
      inheriting their inputs' windows; an outage that recovered
      before the next freshness check is still measured; library,
      CLI (`availability`, required `--from`/`--to`,
      `--min-availability-rate` gate exit 1) and HTTP
      (`GET /availability`, `/availability/{name}`), one shared
      JSON shape

- [x] Feature timeline: one entity's observed history for one
      feature, oldest first — every value serving could ever have
      returned, each entry's serving span (`next_event_time`) and
      last fresh instant (`fresh_through`, exactly-one-TTL-old
      still fresh), and the stale gaps between ageing out and the
      next arrival, summed; defaults are never entries, an unknown
      entity is empty and an unknown feature an error, window
      `[from, to)` on event time with a newest-limit whose
      truncation is stated (`total_matching`); a derived feature's
      timeline is reconstructed from its transitive raw inputs'
      change points judged by the serving rules (a failed or
      stale-input change ends the previous entry without creating
      one); library, CLI (`timeline`) and HTTP
      (`GET /entities/{id}/timeline`), one shared JSON shape
- [x] Vector diff: what changed in one entity's vector between
      two instants — each entry's served value and status then and
      now, classified (unchanged / value_changed / became_observed
      / became_defaulted / still_defaulted) by the serving rules
      at both ends, so an entry that aged out reads
      became_defaulted even though nothing was ingested, a default
      equal to the observed value does not hide the transition,
      and still-defaulted is not a change; numeric delta only
      between observed values, both instants required and a
      reversed pair refused; library, CLI (`diff`,
      `--fail-on-change` gate exit 1) and HTTP
      (`GET /entities/{id}/diff`,
      `/entities/{id}/views/{name}/diff`), one shared JSON shape

- [x] Feature correlation: how numeric features move together
      across entities at one instant — Pearson and Spearman
      (average ranks, ties sharing) over the entities fresh on
      both features, judged by the serving rules so defaults
      never enter the coefficient and two features that merely
      stopped arriving together cannot look redundant; exclusion
      counts name how much of the population each coefficient
      describes, fewer than three paired entities or a constant
      series is undefined with the reason named (never 0), pairs
      sort strongest first with non-numeric features named as
      skipped; library, CLI (`correlation`, `--pair`,
      `--max-abs-pearson` redundancy gate exit 1) and HTTP
      (`GET /correlation`, `/correlation/pair`), one shared JSON
      shape

- [x] Cohort search: which entities' fresh observed values
      satisfy every condition at one instant — predicates
      AND-combined across types (ordering numeric-only, one
      feature twice bounds a range), judged by the serving rules
      so an entity defaulted on any condition feature is
      excluded and counted, never matched on its default (a
      `spend_7d = 0` search finds observed zero spenders, not
      broken pipelines), derived features judged through their
      inputs, matches carrying the values that satisfied the
      conditions, and a limit that caps the listed matches while
      `total_matches` counts everyone and truncation is stated;
      library, CLI (`cohort --where 'spend_7d:gte:30;plan:eq:pro'`,
      `--fail-if-empty` gate exit 1) and HTTP (`GET /cohort`), one
      shared JSON shape

## Quick start

```bash
gradle test   # 630 tests: registry, TTL, point-in-time, vectors, views, batch,
              # training sets, derived, HTTP, snapshot round-trip/restore/file,
              # freshness buckets/derived/view/alerts, distribution windows/
              # derived sampling, drift PSI/KS/TVD, HTTP distribution/drift,
              # CLI args/init/register/view/ingest/serve/batch/freshness/errors,
              # entity/per-feature erasure, compaction anchor/TTL/idempotence,
              # CLI erase/compact, labels typing/all-or-nothing, CLI
              # training-set export/refusals, CLI distribution/drift/PSI alert,
              # value constraints domain/ingest/derived/snapshot/CLI/HTTP,
              # lineage closure/dependents/affected views/HTTP/CLI,
              # deprecation record/store/ingest/dependence/snapshot/HTTP/CLI,
              # batch scoring order/coverage/validation, entity list,
              # CLI/HTTP batch-score gate and refusals,
              # audit record/log/data privacy/JSON/snapshot/CLI/HTTP,
              # concurrent ingest/serve/atomicity/read-parallelism/HTTP,
              # explanation raw/derived/agreement/JSON/CLI/HTTP,
              # expiry forecast boundaries/projection/derived/JSON/CLI/HTTP,
              # availability partition/gaps/derived/JSON/CLI/HTTP,
              # timeline raw/derived/JSON/CLI/HTTP,
              # diff kinds/delta/refresh/derived/JSON/CLI/HTTP,
              # correlation coefficients/ties/exclusion/report/JSON/CLI/HTTP,
              # cohort predicates/default-exclusion/derived/JSON/CLI/HTTP
gradle cli --args="help"   # snapshot CLI: init/register/ingest/serve/explain/
              # freshness/training-set/distribution/drift/erase/compact/
              # lineage/deprecate/reactivate/deprecated/batch-score/audit/expiry/
              # availability/timeline/diff/correlation/cohort
gradle run    # demo: training row vs served vector, pinned churn@v1 vs v2,
              # CSV backfill with a reported bad row, exported training set,
              # derived avg_txn_value fresh vs stale-defaulted, the same
              # store over HTTP, snapshot capture + restore, then the
              # freshness report with its alert list, December's plan
              # distribution and first-half vs second-half drift, the
              # lineage impact of retiring txn_count_7d, the retirement
              # itself (ingest and churn@v3 refused, pinned churn@v2
              # still serving), a batch score of the cohort against
              # churn@v2 with its coverage summary, the explanation of
              # a stale derived entry with its culprit inputs named,
              # the expiry forecast for the next week with its
              # projected alerts, the availability of Dec 1-15 with its
              # outage gaps, the spend and derived avg timelines
              # with their stale gap, the Dec 6 -> Dec 21 vector
              # diff (plan upgraded, txn became defaulted), a
              # correlation cohort (spend = 10x txn, redundant at
              # 0.9, plan skipped by name), a cohort search for
              # high-spend pro entities (the plan-only entity
              # excluded as defaulted, limit truncation stated),
              # then retention
              # compaction, an idempotent entity erasure, and the
              # audit log those mutations left behind, then 4 writers
              # and 4 readers against one store, audit still gapless
```

Core semantics (definitions, TTL boundary, leakage rule) are in
[docs/core.md](docs/core.md); view versioning and the breaking-change
rule are in [docs/views.md](docs/views.md); batch formats and
partial-failure semantics are in [docs/batch.md](docs/batch.md), with
sample files in [examples/](examples/); the training-set leakage rule
and export formats are in [docs/training-set.md](docs/training-set.md);
derived-feature rules are in
[docs/transformations.md](docs/transformations.md); freshness
buckets and alerts are in [docs/freshness.md](docs/freshness.md); distribution
windows, derived sampling and PSI drift are in
[docs/drift.md](docs/drift.md); the snapshot
format and restore rules are in
[docs/persistence.md](docs/persistence.md), with a checked-in example
in [examples/snapshot.jsonl](examples/snapshot.jsonl); the HTTP routes
and serving/ingestion semantics are in [docs/http.md](docs/http.md),
with curl examples in [examples/http.sh](examples/http.sh); the
snapshot CLI commands and exit codes are in [docs/cli.md](docs/cli.md),
with a runnable walkthrough in [examples/cli.sh](examples/cli.sh);
erasure and retention-compaction semantics are in
[docs/lifecycle.md](docs/lifecycle.md); declared value domains and
where they are enforced are in
[docs/validation.md](docs/validation.md); lineage and impact
analysis are in [docs/lineage.md](docs/lineage.md); retiring a
feature — what stops, what keeps serving, and how snapshots
carry it — is in [docs/deprecation.md](docs/deprecation.md);
batch scoring a cohort against a pinned view, and refusing a batch
that is mostly substitutes, is in
[docs/batch-scoring.md](docs/batch-scoring.md); what the audit log
records, what it deliberately never carries, and how snapshots keep
its sequences gapless is in [docs/audit.md](docs/audit.md); the thread-safety contract is in
[docs/concurrency.md](docs/concurrency.md); why a vector holds what
it holds, entry by entry, is in [docs/explain.md](docs/explain.md);
which fresh values stop being fresh inside a horizon, and the
limiting input to refresh first, is in
[docs/expiry.md](docs/expiry.md); availability over a window —
the entity-time partition and outage gaps — is in
[docs/availability.md](docs/availability.md); one entity's
observed history for one feature, serving spans and stale gaps
included, is in [docs/timeline.md](docs/timeline.md); what changed
in one entity's vector between two instants, and which entries
quietly became substitutes, is in [docs/diff.md](docs/diff.md); how numeric features move
together across entities, and when a pair is redundant or
unjudgeable, is in [docs/correlation.md](docs/correlation.md);
finding a cohort from conditions on fresh observed values — and
why a default never matches — is in [docs/cohort.md](docs/cohort.md).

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
- A training row is a served vector read at the label's instant, not
  a separate join that can drift: future values are invisible and TTL
  is judged then, so leakage has no code path to hide in.
- A derived feature is computed, never ingested, and never computed
  from substituted defaults: a missing or stale input defaults the
  derived feature visibly, so no fabricated value looks real.
- Missing or stale is a first-class answer, not an exception:
  vector assembly substitutes the feature's declared default and
  reports which entries were defaulted.
- A snapshot restores whole or not at all: closing counts are
  verified, every rejection names its line, and a derived feature's
  transformation — code, not data — is re-supplied by name rather
  than invented or silently dropped.
- Freshness monitoring is serving's population twin: the fresh
  bucket is exactly the entities `asOf` would serve a real value,
  so a stopped pipeline shows up as a coverage number instead of
  silently defaulting every model call — and an empty store reads
  0% fresh, never 100%.
- Drift never reads an empty window as stable: no observations on
  either side is insufficient data and alerts, because a dead
  pipeline hiding behind a green dashboard is exactly the failure
  monitoring exists to catch.
- The CLI is a shell over the snapshot, not a second store: every
  command loads, applies through the library and saves atomically,
  batch rejects and freshness alerts exit 1 for cron, and a snapshot
  with derived features refuses to open there — transformations are
  code, and the error says so instead of dropping them.
- A labels file is all-or-nothing, unlike a batch ingest: dropping
  bad label rows would silently change the label distribution, so
  the export refuses whole and names every bad row — and it will
  not overwrite its output without `--force`.
- A declared value domain is part of the definition, so it is
  enforced at every entry point by construction: an out-of-domain
  value is rejected at ingest, reported per row in a batch, and a
  derived result outside its domain defaults visibly — bad data
  never reaches a model looking real.
- Lineage is a pure function of the registry, so erasure and
  compaction cannot rewrite the impact answer, and every published
  view version counts — a model pinned to an old version breaks
  just as hard when its feature is retired.
- Deprecation stops new dependence, not old reads: a retired
  feature refuses ingestion and new views with its reason and
  replacement named, while its history and every published view
  keep serving — a pinned model never breaks because the team
  tidied the registry.
- The HTTP layer adds no second semantics: a served vector is the
  library vector with its defaulted names attached, batch ingestion
  keeps its per-row errors, and an unpublished view version is a
  404 — never a silent substitute.
- The audit log records mutations, not data: successful changes
  only, one summary per batch, sequences gapless across snapshots —
  and never an entity id or a value, so the log can be shared with
  whoever needs to know how the store got its shape without handing
  them the data, and an erasure stays erased in its own proof.
- Concurrency is a lock, not a hope: one fair read-write lock makes
  every operation atomic, reads parallel and writers unstarvable —
  and the transformation purity rule (pure functions of their
  inputs) is what makes holding the read lock across user code safe.
- An explanation is judged by the serving rules, not narrated after
  the fact: its vector is identical to the served vector and its
  statuses are the freshness buckets for one entity, so "why is
  this a default?" has one answer — stale pipeline, missing
  coverage, or broken transformation — and each points at its fix.
