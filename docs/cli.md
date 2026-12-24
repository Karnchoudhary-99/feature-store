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
| `features` | | List registered features with type, default and TTL. |
| `view` | `--name --version --features a,b,c [--description text]` | Publish a view version. Unregistered features and re-published versions are refused. |
| `views` | `[--name churn]` | List published view versions in order. |
| `ingest` | `--entity --feature --value --at` | Record one value. `--at` is required — an ISO-8601 instant or epoch seconds, never silently "now" — so event time is always the caller's choice. |
| `ingest-batch` | `--file path [--format csv\|jsonl]` | Ingest a batch file (format from the extension when omitted). Good rows land and are saved even when neighbours are bad; rejected rows come back with line numbers. |
| `serve` | `--entity (--features a,b,c \| --view churn@v1) [--at instant]` | Serve a vector. `--at` reads point-in-time (a training row, reproducible from the shell); default is now. Defaulted entries — missing or stale — are named in `defaulted`, never hidden. An unknown entity defaults visibly; an unpublished pin is an error. |
| `freshness` | `[--at instant] [--view churn@v1 \| --features a,b] [--min-fresh-rate 0.9]` | Per-feature fresh/stale/missing/unavailable buckets and fresh rate. With `--min-fresh-rate`, features below the threshold are listed in `alerts`. |
| `erase` | `--entity id [--feature name]` | Erase an entity's values (right to be forgotten), or one feature's history for it. Idempotent: an unknown entity reports `existed:false` and still exits 0. See [lifecycle.md](lifecycle.md). |
| `compact` | `--before instant [--feature name]` | Retention compaction: drop history older than the cutoff, keeping the value held at the cutoff. `--before` is required, never silently "now". See [lifecycle.md](lifecycle.md). |
| `stats` | | Snapshot counts: features, derived, views, values, entities. |

## Exit codes

- `0` — success.
- `1` — an operational signal a script should notice: batch rows were
  rejected (the good rows were still saved), or a feature's fresh
  rate is below `--min-fresh-rate`. This is the cron alert path:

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
ingest with a reported bad row, a freshness alert, retention
compaction keeping the cutoff anchor, and an idempotent erasure.
