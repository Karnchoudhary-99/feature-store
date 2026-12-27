# HTTP serving API

`FeatureStoreHttpServer` puts the store behind HTTP using only the
JDK's built-in server (`com.sun.net.httpserver`) — no runtime
dependencies, like the rest of the project. Every response is JSON;
every failure is `{"error":"…"}` with a matching status code
(400 validation, 404 unknown route/feature/view, 405 wrong method,
413 body over 1 MiB).

```java
FeatureStore store = new FeatureStore();
// … register features/views, ingest …
try (FeatureStoreHttpServer http = new FeatureStoreHttpServer(store, 8080)) {
    http.start();
    // serve until close()
}
```

The two-argument constructor binds **loopback**; a three-argument
form takes an explicit `InetAddress`. There is deliberately no auth
in this layer — put a gateway in front before exposing it beyond
the host. Requests dispatch on a thread pool under the store's own
lock — GET routes read in parallel, POST routes write exclusively —
so concurrent HTTP and library use stay consistent (see
[concurrency.md](concurrency.md)).

## Routes

| Route | What it returns |
| --- | --- |
| `GET /health` | `{"status":"ok","features":N,"derived_features":N,"views":N,"entities":N}` |
| `GET /features` | every definition: name, type, default, `ttl_seconds` (null = never stale), `derived`, `inputs` for derived features, `constraints`, and `deprecated` with the `deprecation` object (reason, replacement, `deprecated_at`; null when active — see [deprecation.md](deprecation.md)) |
| `GET /features/{name}` | one definition, or 404 |
| `GET /features/{name}/lineage` | upstream inputs (direct/transitive/raw, depth), downstream dependents, and direct/affected view versions with `via_features`, or 404 (see [lineage.md](lineage.md)) |
| `GET /audit?action=…&subject=…&since=…&limit=…` | the audit log, oldest first, filters combining, `count` + `last_sequence` leading (see [audit.md](audit.md)); read-only, and no event carries an entity id or a value |
| `GET /deprecated` | retirement checklist: every deprecated feature with `still_in_use` and the direct/affected published view versions still depending on it (see [deprecation.md](deprecation.md)) |
| `GET /views` | every published version of every view |
| `GET /views/{name}` | the latest version |
| `GET /views/{name}/{version}` | one exact version (`2` or `v2`); 404 lists the published versions |
| `GET /entities/{id}/features?names=a,b&at=…` | a vector for exactly those features, in that order |
| `GET /entities/{id}/views/{name}?version=1&at=…` | a vector in pinned view order |
| `GET /entities/{id}/timeline?feature=name&from=…&to=…&limit=…` | one entity's observed history for one feature, oldest first, with serving spans and stale gaps; window `[from, to)` on event time (either bound optional), `limit` keeps the newest with truncation stated, derived features reconstructed from inputs; unknown feature 404 (see [timeline.md](timeline.md)) |
| `GET /entities/{id}/diff?names=a,b&from=…&to=…` | what changed in that vector between the two instants: each entry's served value/status then and now, classified, derived inheriting inputs; both instants required, reversed pair 400 (see [diff.md](diff.md)) |
| `GET /entities/{id}/views/{name}/diff?version=1&from=…&to=…` | the same diff against a pinned view version (omitting `version` diffs the latest and names it); unpublished pin 404 |
| `GET /correlation?at=…` | how numeric features move together across entities at that instant (default now): Pearson + Spearman over entities fresh on both, strongest pair first, non-numeric named as skipped; `view` + `version` scope to a pinned view, `names=a,b,c` to an ad-hoc list; undefined pairs carry null coefficients beside their status (see [correlation.md](correlation.md)) |
| `GET /correlation/pair?a=name&b=name&at=…` | one pair; unknown feature 404, non-numeric side or self-pair 400; same JSON shape as the CLI `correlation` command |
| `GET /cohort?where=spend_7d:gte:30;plan:eq:pro&at=…&limit=N` | which entities' fresh observed values satisfy every clause at that instant (default now); same clause syntax and JSON shape as the CLI `cohort` command, derived features judged through their inputs, defaulted entities excluded and counted, `limit` caps listed matches while `total_matches` counts everyone; missing/bad `where` is 400 (see [cohort.md](cohort.md)) |
| `POST /batch-score?view=churn&version=1&at=…` | score a cohort at one instant; body is one entity id per line (`#` comments ignored, duplicates refused), `names=a,b` instead of `view` scores an ad-hoc list (exactly one of the two); coverage summary leads the response (see [batch-scoring.md](batch-scoring.md)) |
| `POST /ingest` | one JSON row → `201 {"ingested":1}` |
| `POST /ingest/batch?format=jsonl\|csv` | a batch body → counts plus per-row errors |
| `GET /freshness?at=…` | per-feature staleness/coverage across every known entity; `view`+`version` scope to a pinned view |
| `GET /freshness/{name}?at=…` | one feature's freshness row, or 404 |
| `GET /expiry?within_days=…&at=…` | which fresh values stop being fresh inside the horizon; exactly one of `within_days`/`within_hours`/`within_minutes`, required; `view`+`version` scope (see [expiry.md](expiry.md)) |
| `GET /expiry/{name}?within_days=…` | one feature's expiry row, or 404 |
| `GET /availability?from=…&to=…` | availability over `[from, to)`: entity-time partition and outage gaps; `view`+`version` scope (see [availability.md](availability.md)) |
| `GET /availability/{name}?from=…&to=…` | one feature's availability row, or 404 |
| `GET /distribution?from=…&to=…` | per-feature distribution of observed values over `[from, to)`; `view`+`version` scope to a pinned view |
| `GET /distribution/{name}?from=…&to=…` | one feature's distribution, or 404 |
| `GET /drift?baseline_from=…&baseline_to=…&current_from=…&current_to=…` | per-feature drift between the two windows, with `drifted` / `insufficient_data` lists; `view`+`version` scope |
| `GET /drift/{name}?baseline_from=…&…` | one feature's drift row, or 404 |

## Serving semantics

A served vector looks like:

```json
{"entity_id":"user-42","view":"churn@v1","at":"2026-12-20T00:00:00Z",
 "features":{"plan":"pro","is_active":true},"defaulted":[]}
```

- `features` keeps serving order (the positional contract), values
  are natively typed, and `defaulted` names — in serving order —
  every entry that is the declared default because the real value
  was missing or stale. A caller can always tell real from
  substitute.
- `at` is an ISO-8601 instant or epoch seconds. Omit it to serve
  "now"; give a past instant for the point-in-time read — the same
  assembly path training rows use, so an HTTP read at a label's
  instant is exactly what the model would have seen then.
- `version` pins a view. Omit it and the latest is served, but the
  response always names the version actually served (`"view"`), so
  an unpinned consumer can see what it got. An unpublished version
  is a 404 listing what exists — never a silent substitute.
- An unknown entity is not an error: every feature defaults and is
  named in `defaulted`, exactly as in the library. An unknown
  *feature* name is a 400, as are duplicate or empty names in
  `names`.

## Ingestion semantics

`POST /ingest` takes the same flat row as JSONL batch ingestion:

```json
{"entity_id":"user-42","feature":"plan","value":"pro",
 "event_time":"2026-12-11T00:00:00Z"}
```

Values are coerced against the registered type; a derived feature
refuses ingestion with the reason. `POST /ingest/batch` accepts a
whole JSONL or CSV body and keeps the library's partial-failure
semantics: good rows land, bad rows come back as
`{"line":N,"message":"…"}` (CSV's header is line 1), and the
response carries `total` / `ingested` / `rejected` counts. A bad
CSV header is a file-level 400, since no row could be read safely.

## Freshness semantics

`GET /freshness` is the monitoring twin of serving: for each
feature, how many known entities would be served a real value at
`at` (default now), and how many are `stale`, `missing` or
`unavailable` (derived transformation failing) — with rates,
newest/oldest event times, median/max age, and the affected
entity ids. It is point-in-time like serving, so a past `at`
rebuilds the report for an incident. Scope it to what a deployed
model reads with `?view=churn&version=1`; omit `version` for the
latest, which the response names. Bucket rules are in
[freshness.md](freshness.md).

## Distribution and drift semantics

`GET /distribution` describes what each feature's observed values
looked like over `[from, to)`: observation and entity counts,
coverage of the known population, numeric summary
(`min`/`max`/`mean`/`std_dev`/`median`/`p25`/`p75`/`p90`, or
`null`) and per-category `count`/`share`. `GET /drift` compares a
baseline window with a current one: `status`
(`STABLE`/`MODERATE`/`SIGNIFICANT`/`INSUFFICIENT_DATA`), `psi`,
the type-specific metrics (`ks_statistic` and mean/median shift
for numeric, `total_variation` and category movement for
categorical/boolean — the others `null`), and both windows'
distributions nested as `baseline` / `current`. An empty window
is `INSUFFICIENT_DATA` with `psi: null`, never a stable reading.
Window bounds are required query parameters (a missing one is a
400, not a guessed default) and accept an ISO-8601 instant or
epoch seconds; `view`/`version` scoping matches freshness.
Window, sampling and scoring rules are in [drift.md](drift.md).

Runnable curl examples are in
[examples/http.sh](../examples/http.sh).
