# Feature correlation

How two numeric features move together across entities at one
instant — the redundancy question a model owner asks before paying
to maintain both. If `spend_7d` and `txn_count_7d` correlate at
0.98, one of them is mostly carrying the other's signal, and the
pair is a candidate for dropping one side (or for noticing that a
pipeline is deriving one from the other by accident). Where
[drift](drift.md) compares one feature between two windows and
[freshness](freshness.md) counts who is serving substitutes,
correlation compares two features across the population at one
instant.

```java
CorrelationReport report = store.correlations("churn", 2, dec5);
report.summary();
// correlation at 2026-12-06T00:00:00Z for churn@v2: 3 pairs over 5 entities, skipped non-numeric [plan]
//   txn_count_7d ~ spend_7d: pearson 1.000, spearman 1.000 (very_strong positive, 5/5 entities paired)
//   ...
report.redundantPairs(0.9);   // the drop-one candidates
store.correlation("txn_count_7d", "spend_7d", dec5);
```

## Who pairs up

An entity contributes a pair only when **both** features would
serve a real, fresh value for it at the judged instant — the same
judgement serving and freshness use: future values invisible,
exactly one TTL old still fresh, a derived feature inheriting its
inputs (a stale input or a failing transformation excludes the
entity). Defaults never enter the coefficient. That is the whole
point: correlating defaults would invent agreement between two
features that merely stopped arriving for the same entities, and
the "redundancy" would vanish the moment the pipelines recovered.

Every pair carries its exclusion counts — `paired_entities`,
`only_a`, `only_b`, `neither`, summing to `known_entities` — so a
coefficient computed from three entities cannot masquerade as one
computed from three thousand. `paired_rate` is the fraction of the
population the coefficient describes.

## Two coefficients

- **Pearson** measures linear agreement and is dragged by
  outliers.
- **Spearman** — Pearson over average ranks, ties sharing their
  mean rank — measures monotone agreement and is not.

High Spearman with modest Pearson means the pair moves together
but not in a straight line; dropping one still loses the shape.
`strength` (`very_strong` ≥ 0.9, `strong` ≥ 0.7, `moderate` ≥ 0.4,
`weak` ≥ 0.2, else `negligible`, on `|pearson|`) and `direction`
are scanning labels, never substitutes for the coefficient and the
paired count beside it.

## Undefined is stated, never zero

| Status | Meaning |
| --- | --- |
| `ok` | a coefficient was computed |
| `insufficient_data` | fewer than 3 paired entities — two points always correlate at exactly ±1, which says nothing |
| `constant` | one side never varies across the paired entities — correlation with a constant is mathematically undefined, not 0 |

Undefined pairs carry `null` coefficients in JSON, beside the
status. "Insufficient data" and "no relationship" are opposite
findings, and the wire shape keeps them opposite. An undefined
pair is also never *redundant*: no evidence of duplication is not
evidence of independence.

## Scopes

- Library: `correlation(a, b, at)` for one pair (a non-numeric
  side is refused — correlation is not defined for it, and a
  silent skip in a two-feature call would hide the mistake);
  `correlations(at)`, `correlations(names, at)`,
  `correlations(view, at)` and `correlations(name, version, at)`
  for every numeric pair in a scope. Pairs sort strongest first
  by `|pearson|`, undefined last, name order breaking ties.
  Non-numeric features in a report scope are named in
  `skipped_features`, never silently dropped.
- CLI: `correlation [--at instant] [--pair a,b | --view churn@v1 |
  --features a,b,c] [--max-abs-pearson 0.9]`. No scope means every
  registered feature. The gate exits 1 when any pair reaches the
  threshold — a redundancy candidate for cron to flag — and the
  report still prints. (A snapshot holds no derived features, so
  pairs here are raw; the library/HTTP report pairs derived
  features through their inputs.)
- HTTP: `GET /correlation?at=…` (optionally `view` + `version`,
  or `names=a,b,c`) and `GET /correlation/pair?a=…&b=…&at=…`.
  Unknown feature on the pair route is 404, a non-numeric side or
  a self-pair is 400. One JSON shape across CLI and HTTP.
