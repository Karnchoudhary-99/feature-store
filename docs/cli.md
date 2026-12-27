# CLI over a snapshot file

The store is usable from the shell without writing Java. Every
command names the snapshot explicitly; mutating commands load it,
apply the change through the same library calls an embedding program
would make, and save it back atomically. The CLI adds no second
semantics — a served vector is the library vector, a refused view is
refused by the library's rules, batch rows keep their per-row errors.

```bash
gradle cli --args="help"
# or, from a built jar/classes:
java -cp build/classes/java/main com.karn.featurestore.FeatureStoreCli help
```

## Commands

All commands take `--store <path>` (flags accept `--name value` and
`--name=value`). Output is one JSON object on stdout; errors are
`error: ...` on stderr.

| Command | Flags | Does |
| --- | --- | --- |
| `init` | `[--force]` | Create an empty store. Refuses to overwrite without `--force`. |
| `register` | `--name --type --default [--ttl-days N \| --ttl-hours N \| --ttl-minutes N]` | Register a feature (`numeric` / `categorical` / `boolean`). Definitions are immutable; re-registering is an error. |
| `features` | | List registered features with type, default, TTL, constraints and deprecation state (`deprecated` plus the `deprecation` object, null when active). |
| `view` | `--name --version --features a,b,c [--description text]` | Publish a view version. Unregistered features and re-published versions are refused. |
| `views` | `[--name churn]` | List published view versions in order. |
| `ingest` | `--entity --feature --value --at` | Record one value. `--at` is required — an ISO-8601 instant or epoch seconds, never silently "now" — so event time is always the caller's choice. |
| `ingest-batch` | `--file path [--format csv\|jsonl]` | Ingest a batch file (format from the extension when omitted). Good rows land and are saved even when neighbours are bad; rejected rows come back with line numbers. |
| `serve` | `--entity (--features a,b,c \| --view churn@v1) [--at instant]` | Serve a vector. `--at` reads point-in-time (a training row, reproducible from the shell); default is now. Defaulted entries — missing or stale — are named in `defaulted`, never hidden. An unknown entity defaults visibly; an unpublished pin is an error. |
| `freshness` | `[--at instant] [--view churn@v1 \| --features a,b] [--min-fresh-rate 0.9]` | Per-feature fresh/stale/missing/unavailable buckets and fresh rate. With `--min-fresh-rate`, features below the threshold are listed in `alerts`. |
| `expiry` | `(--within-days N \| --within-hours N \| --within-minutes N) [--at instant] [--view churn@v1 \| --features a,b] [--min-projected-fresh-rate 0.9]` | Which fresh values stop being fresh inside the horizon if nothing new is ingested (see [expiry.md](expiry.md)). Horizon required, never defaulted; exit 1 below the projected-rate gate, forecast still prints. |
| `availability` | `--from instant --to instant [--view churn@v1 \| --features a,b] [--min-availability-rate 0.9]` | How available each feature was over `[from, to)`: fresh/stale/missing entity-time and outage gaps (see [availability.md](availability.md)). Both bounds required; exit 1 below the availability gate, report still prints. |
| `timeline` | `--entity id --feature name [--from instant] [--to instant] [--limit N]` | One entity's observed history for one feature, oldest first: serving span, `fresh_through` and stale gaps per entry (see [timeline.md](timeline.md)). Window is `[from, to)` on event time, either bound optional; `--limit` keeps the newest and truncation is stated. Unknown entity is empty, unknown feature exits 2. A snapshot holds no derived features, so entries here are raw. |
| `diff` | `--entity id (--features a,b,c \| --view churn@v1) --from instant --to instant [--fail-on-change]` | What changed in one entity's vector between two instants: each entry's served value/status then and now, classified (see [diff.md](diff.md)). Both instants required, never silently "now"; reversed pair exits 2, not swapped. Exit 1 with `--fail-on-change` when any entry changed, diff still prints. A snapshot holds no derived features, so entries here are raw. |
| `correlation` | `[--at instant] [--pair a,b \| --view churn@v1 \| --features a,b,c] [--max-abs-pearson 0.9]` | How numeric features move together across entities at one instant: Pearson + Spearman over entities fresh on both, defaults never entering the coefficient (see [correlation.md](correlation.md)). No scope = every registered feature; non-numeric features named as skipped. Fewer than 3 paired entities or a constant series is undefined with the reason named, never 0. Exit 1 when any pair reaches `--max-abs-pearson`, report still prints. A snapshot holds no derived features, so pairs here are raw. |
| `cohort` | `--where 'spend_7d:gte:30;plan:eq:pro' [--at instant] [--limit N] [--fail-if-empty]` | Which entities' fresh observed values satisfy every clause at one instant (see [cohort.md](cohort.md)). Clauses are `feature:operator:value` separated by `;`, AND-combined, ordering numeric-only, one feature twice bounds a range. An entity defaulted on any clause feature is excluded and counted, never matched on its default; `--limit` caps listed matches while `total_matches` counts everyone. Exit 1 with `--fail-if-empty` when nobody matches, result still prints. A snapshot holds no derived features, so clauses here are raw. |
| `training-set` | `--labels file (--view churn@v1 \| --features a,b) --out file [--format csv\|jsonl] [--labels-format csv\|jsonl] [--label-type auto\|numeric\|boolean\|string] [--force]` | Export a point-in-time training set (see below). Prints a JSON summary; the store is read, never mutated. |
| `distribution` | `--from instant --to instant [--view churn@v1 \| --features a,b]` | Per-feature distribution over `[from, to)`: observations, coverage, numeric summary or category counts/shares; `empty_features` names features with no observation. Both bounds required. |
| `drift` | `--baseline-from --baseline-to --current-from --current-to [--view churn@v1 \| --features a,b] [--min-psi 0.25]` | Drift between two windows (PSI, KS/shift or total variation, nested baseline/current distributions). All four bounds required. With `--min-psi`, alerting features are listed in `alerts`. |
| `erase` | `--entity id [--feature name]` | Erase an entity's values (right to be forgotten), or one feature's history for it. Idempotent: an unknown entity reports `existed:false` and still exits 0. See [lifecycle.md](lifecycle.md). |
| `compact` | `--before instant [--feature name]` | Retention compaction: drop history older than the cutoff, keeping the value held at the cutoff. `--before` is required, never silently "now". See [lifecycle.md](lifecycle.md). |
| `stats` | | Snapshot counts: features, derived, views, values, entities. |
| `deprecate` | `--feature name --reason text [--replacement name] --at instant` | Retire a feature (see [deprecation.md](deprecation.md)). `--at` is required, never silently "now". History and pinned views keep serving; ingestion and new view versions naming it are refused with the reason and replacement. |
| `reactivate` | `--feature name` | Undo a deprecation. Reactivating a feature that is not deprecated exits 2. |
| `deprecated` | | Retirement checklist: every deprecated feature with the published view versions still depending on it (`still_in_use`, direct/affected views). A snapshot holds no derived features, so dependence here is direct naming only. |
| `batch-score` | `(--entities a,b,c \| --entities-file path) (--features a,b,c \| --view churn@v1) [--at instant] [--min-fully-observed-rate 0.9]` | Score a cohort at one instant (see [batch-scoring.md](batch-scoring.md)). Entities file is one id per line (`#` comments ignored, duplicates refused with line numbers). Coverage summary leads the JSON; with the rate gate, rows still print but exit is 1 below the threshold. |
| `audit` | `[--action feature-deprecated] [--subject plan\|churn@v1] [--since sequence] [--limit N]` | The audit log: every successful mutation, oldest first, sequences gapless from 1 (see [audit.md](audit.md)). Filters combine; `--limit` keeps the newest. An unknown `--action` exits 2 listing the valid names. No event carries an entity id or a value. |
| `lineage` | `--feature name` | What the feature reads, what reads it, and which view versions a change affects (see [lineage.md](lineage.md)). A snapshot holds no derived features, so dependents are empty here; unknown features exit 2, never an empty lineage. |

## Exit codes

- `0` — success.
- `1` — an operational signal a script should notice: batch rows were
  rejected (the good rows were still saved), a feature's fresh
  rate is below `--min-fresh-rate`, or a feature alerts at
  `--min-psi` (insufficient data always alerts — an empty window
  never reads stable). This is the cron alert path:

  ```bash
  gradle cli --args="freshness --store store.jsonl --min-fresh-rate 0.9" \
    || echo "feature freshness below threshold"
  ```

- `2` — usage, domain or I/O error: unknown command or flag, a
  missing store file (run `init` first — a typo'd path must not
  silently become a fresh store), an unregistered feature, a corrupt
  snapshot, a bad CSV header.

An empty store reads 0% fresh, so the freshness alert fires on a
store with no data instead of reporting healthy.

## Training-set export

The labels file is CSV with header `entity_id,event_time,label`
(any column order) or JSONL objects with exactly those keys;
`event_time` is an ISO-8601 instant or epoch seconds — the leakage
boundary each row is read as of. Formats come from the file
extensions, or `--labels-format` / `--format` when the names do not
say. The export itself is the library export: same columns, and
`defaulted_features` keeps naming substituted entries.

Two refusals are deliberate:

- **A bad label row refuses the whole export**, naming every bad
  row by line. Batch ingestion keeps good rows because a backfill
  can be replayed; dropping bad label rows would silently change
  the label distribution, so nothing is written until the file is
  fixed whole.
- **`--out` is not overwritten without `--force`**, and the write
  goes through a sibling temp file plus an atomic move, so a crash
  never leaves a truncated set for a training job to pick up.

Label typing defaults to `auto`: JSONL labels keep their native
type; CSV labels read as boolean (`true`/`false`), then finite
number, then string. Pin `--label-type string` (or `numeric` /
`boolean`) when a category looks numeric — `007` the class is not
7 the number, and the CLI will not guess once told. A blank label
is always an error. Stdout summarises the export as JSON: view,
rows, fully-observed rows, and per-feature defaulted counts/rates —
how much of the set is real, before the model finds out.

## Derived features

A snapshot that declares derived features cannot be opened by the
CLI: transformations are code and do not serialize, so restoring one
needs them supplied by name from Java (see
[persistence.md](persistence.md)). The CLI says so and exits 2 rather
than silently dropping the derived definitions. Register, ingest and
serve raw features from the shell; keep derived definitions in code.

## Example

[examples/cli.sh](../examples/cli.sh) runs the whole flow against a
throwaway store: init, register, publish `churn@v1`, ingest, serve
the pinned view (one entry stale and named as defaulted), batch
ingest with a reported bad row, a freshness alert, a training-set
export from [examples/labels.csv](../examples/labels.csv), a
distribution report, a drift alert, retention compaction keeping
the cutoff anchor, and an idempotent erasure.
