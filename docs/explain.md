# Serving explanation

A served vector names its defaulted entries, but "defaulted" alone
cannot tell a stopped pipeline from a never-covered entity from a
broken transformation — and each has a different fix. `explain`
answers, for one entity at one instant, why every entry of the
vector holds the value it holds.

```java
VectorExplanation why = store.explain("user-42", "churn", 2, at);
why.fullyObserved();        // every entry a real value?
why.defaultedNames();       // substitutes, in serving order
why.entry("avg_txn_value"); // status, event, age, TTL, inputs…
why.vector();               // identical to store.vector(...)
```

Overloads take an ad-hoc feature list, a `FeatureView`, or a pinned
view name + version; `explain(entity, feature, at)` explains one
entry. The CLI (`explain --entity … --view churn@v1 [--at …]`) and
HTTP (`GET /entities/{id}/explain?names=…`,
`GET /entities/{id}/views/{name}/explain?version=…`) render one
shared JSON shape. A snapshot holds no derived features, so CLI
entries are raw; the library and HTTP nest the derived input chain.

## Statuses

The statuses are exactly the freshness buckets, judged for one
entity instead of a population, so an explanation and a freshness
report at the same instant cannot disagree:

| status | meaning | fix it points at |
|---|---|---|
| `fresh` | a real value was served — recorded at or before the instant, inside its TTL; for a derived feature, every input fresh and the transformation produced an in-domain value | none |
| `stale` | a value exists but is older than the TTL (derived: an input is stale, none missing); the default was served | the pipeline stopped or slowed |
| `missing` | no value at or before the instant — never ingested, erased, compacted away, or only recorded in the future (derived: an input is missing); the default was served | coverage: the entity was never reached |
| `unavailable` | derived only: inputs all fresh, but the transformation threw or returned a value outside its declared type/domain; the default was served | the transformation code |

Missing outranks stale, stale outranks unavailable — the same
inheritance as freshness. A raw feature is never unavailable: a
stored value was validated at ingest.

## What each entry carries

- `value` — what was actually served (observed value when fresh,
  the declared default otherwise), and `observed_value` — the real
  value behind the entry when one exists: the stored value for a
  raw feature, fresh *or stale* (what the pipeline last sent), the
  computed value for a fresh derived feature, and `null` when
  missing or when a derived feature defaulted, because computing
  one from substitutes would fabricate it.
- `event_time`, `age_seconds`, `ttl_seconds`, `expires_at` — when
  the observed value became true, how old it was at the read
  instant, the TTL it was judged against, and when it stops (or
  stopped) being fresh. A value exactly at its expiry is still
  fresh. For a derived feature the event time is the newest
  input's (the same timestamp `asOf` reports), the TTL is `null`
  (freshness is inherited), and expiry is the earliest input
  expiry — the limiting input.
- `next_event_time` — for a raw feature with nothing at or before
  the instant, the first recorded event after it: proof the value
  exists but is in the future and stays invisible to the
  point-in-time read. Its value is never shown.
- `deprecated` — the feature is retired. Deprecation stops new
  dependence, not serving, so a deprecated feature still explains
  as fresh when its history is fresh; the flag says not to build
  on it.
- `detail` — one human sentence naming the cause.
- `inputs` — for a derived feature, every input's explanation,
  recursively, in declaration order. `blockingInputs()` in the
  library is the subset that kept it from being fresh.

Absent facts render as JSON `null`, never omitted: a missing
entry's `event_time` being null is the information.

## Agreement by construction

The explanation is judged by the same rules as serving — future
values invisible, exactly one TTL old still fresh, a derived
feature computed from point-in-time inputs and never from
substitutes — so `explanation.vector()` is identical to the served
vector (values, order, defaulted names) and the statuses match the
freshness buckets. A derived transformation is re-run to capture
its failure reason for the detail sentence; transformations are
pure functions of their inputs, so re-running one changes nothing.

An unknown entity explains as every entry missing, exactly as it
would serve. A bad request — empty or duplicate feature list,
unknown feature, unpublished view version, blank entity — is
refused: an explanation of a typo must not read as "missing".

## The gate

`explain --require-fully-observed` exits 1 when any entry is a
substitute, printing the explanation either way — the single-entity
twin of batch scoring's coverage gate, for a job that must not
predict on defaults and wants the reason in the log when it
refuses.
