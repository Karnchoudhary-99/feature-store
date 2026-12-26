# Batch scoring

Single-entity serving answers "what does the model see for this
user right now?" Batch scoring is the nightly-job twin: score a
whole cohort against one pinned feature contract at one instant,
with the coverage summary up front so the job can refuse to predict
on substitutes.

## Library

```java
BatchScoreResult result = store.batchScore(
        List.of("user-42", "user-7", "ghost"), "churn", 2, instant);
result.fullyObservedRows();   // rows with no defaulted entry
result.fullyObservedRate();   // ... as a fraction of the batch
result.defaultedCounts();     // per feature, in view order, zeros kept
result.rows();                // BatchScoreRow(entityId, vector), cohort order
```

Ad-hoc feature lists and `FeatureView` objects have overloads too.
Every row is assembled by the identical path as `vector(...)`, so a
batch row and a served vector for the same entity at the same
instant cannot disagree — including TTL staleness, point-in-time
reads (future values are invisible), derived features, and
deprecated features still serving through pinned views.

## Rules

- **Validated whole, before any row is scored.** An empty entity
  list, a blank or duplicate entity id, an empty or duplicate
  feature list, an unknown feature, or an unpublished view version
  refuses the run outright. Scoring half a batch and failing midway
  — or silently scoring one entity twice — corrupts whatever
  consumes the rows far worse than a clean refusal.
- **Unknown entities are not an error.** They score as fully
  defaulted rows, named as such, exactly as single serving treats
  them. A cohort file with a stale id shows up in the coverage
  summary instead of vanishing or failing the run.
- **The summary leads.** `fullyObservedRows`, `fullyObservedRate`
  and per-feature `defaultedCounts` (every feature present, zero
  included) say how much of the batch is real before a single row
  is read. A run where half the rows defaulted the same feature is
  a data problem wearing a model's clothes.
- **The pin is recorded.** `viewId` names the pinned view
  (`churn@v2`), or is empty for an ad-hoc list — the same audit
  contract as a training set.

## CLI

```bash
feature-store batch-score --store store.jsonl \
  --entities-file examples/entities.txt --view churn@v1 \
  --at 2026-12-05T00:00:00Z --min-fully-observed-rate 0.9
```

`--entities a,b,c` takes the cohort inline; `--entities-file` reads
one id per line (`#` comments and blank lines ignored, duplicates
refused with their line number). `--features a,b,c` scores an
ad-hoc list instead of `--view name@vN`. `--at` defaults to now.
With `--min-fully-observed-rate`, the rows still print but the exit
code is 1 when coverage is below the threshold — cron-friendly,
like the freshness and drift alerts.

## HTTP

```bash
curl -X POST "$BASE/batch-score?view=churn&version=1&at=2026-12-05T00:00:00Z" \
  -H 'Content-Type: text/plain' --data-binary @examples/entities.txt
```

The body is the same one-id-per-line entity list the CLI file
takes; `names=a,b` scores an ad-hoc list instead of `view` (exactly
one of the two). Omitting `version` scores the latest published
version and the response names the pin actually served. CLI and
HTTP render the identical JSON shape (`BatchScoreJson`): view, at,
feature names, coverage summary, then rows in cohort order, each
naming its defaulted entries.
