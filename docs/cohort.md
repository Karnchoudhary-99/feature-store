# Cohort search

Which entities are actually in a segment right now — high spenders
on the pro plan, active users with a falling txn count — judged on
the values serving would return at one instant. Where
[freshness](freshness.md) counts who is serving substitutes and
[batch scoring](batch-scoring.md) scores a cohort you already
named, cohort search *finds* the cohort from conditions on fresh
observed values.

```java
CohortSearchResult result = store.cohortSearch(List.of(
        CohortPredicate.gte("spend_7d", 30),
        CohortPredicate.eq("plan", "pro")), dec5);
result.summary();
// cohort at 2026-12-06T00:00:00Z where spend_7d >= 30.0 and plan = pro: 3 of 6 entities matched (5 evaluated, 1 excluded as defaulted)
//   cohort-3 {spend_7d=30.0, plan=pro}
//   ...
result.entityIds();   // the cohort itself, entity-id order
```

Predicates combine with AND. Operators are `eq`/`ne` for every
type and `lt`/`lte`/`gt`/`gte` for numeric features only — an
ordering operator on a categorical feature is refused, because
"plan greater than pro" invents an ordering nobody declared. One
feature may be bounded by two predicates to form a range
(`spend_7d >= 30` and `spend_7d < 100`). An unknown feature, a
value of the wrong type and an exact duplicate predicate are
refused; a value outside the feature's declared domain is not —
it matches nobody, which is the honest answer to a legitimate
question.

## Defaults never match

An entity matches only when **every** predicate feature would
serve a real, fresh value for it at the judged instant — the same
judgement serving and freshness use: future values invisible,
exactly one TTL old still fresh, a derived feature inheriting its
inputs (a stale input or a failing transformation excludes the
entity). An entity defaulted on any predicate feature is
*excluded and counted*, never matched — not even when the default
itself satisfies the predicate. Searching `spend_7d = 0` must find
entities observed spending nothing, not every entity whose spend
pipeline stopped reporting; a cohort built on substitutes is a
cohort of the default value, not of the entities.

Every result carries the honest counts: `known_entities`,
`evaluated_entities` (fresh on every predicate feature, the only
ones that could match), `excluded_entities`, `total_matches`,
`matched_rate` over everyone known and
`matched_rate_of_evaluated` over those who could match. Each match
carries the fresh values that satisfied the predicates, so a
caller can see why an entity is in the cohort without serving it
again and hoping the values have not moved.

## Limits state their truncation

`cohortSearch(predicates, at, limit)` caps the listed matches at
`limit` (entity-id order) while `total_matches` still counts
everyone and `truncated` says the list was capped — a capped list
never reads as the whole cohort.

## Surfaces

- Library: `cohortSearch(predicates, at)` and
  `cohortSearch(predicates, at, limit)`, with
  `CohortPredicate.eq/ne/lt/lte/gt/gte` factories.
- CLI: `cohort --where 'spend_7d:gte:30;plan:eq:pro'
  [--at instant] [--limit N] [--fail-if-empty]`. Clauses are
  `feature:operator:value` separated by `;`; the value is read
  against the registered type, and a categorical value may contain
  `:` but not `;`. Exit 1 with `--fail-if-empty` when nobody
  matches — the result still prints, so the job sees the counts.
  (A snapshot holds no derived features, so clauses here are raw;
  the library/HTTP search judges derived features through their
  inputs.)
- HTTP: `GET /cohort?where=spend_7d:gte:30;plan:eq:pro&at=…&limit=N`,
  the same clause syntax and the same JSON shape as the CLI.
  A missing `where`, an unknown feature or a bad clause is 400.
