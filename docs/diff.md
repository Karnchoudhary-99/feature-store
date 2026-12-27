# Vector diff

What changed in one entity's vector between two instants: every
entry's served value and status then and now, classified. Where the
[explanation](explain.md) says why a vector held what it held at one
instant, the [timeline](timeline.md) lists one feature's whole
history, and [drift](drift.md) compares a population between
windows, a diff answers the debugging question between two
predictions — "the score moved; which inputs moved, and did any of
them quietly become a substitute?"

```java
VectorDiff diff = store.diff("user-42", "churn", 2, dec6, dec21);
diff.summary();
// diff for user-42 against churn@v2 2026-12-06T00:00:00Z -> 2026-12-21T00:00:00Z: 2/3 changed, became defaulted [txn_count_7d]
//   plan: value_changed free -> pro (fresh -> fresh)
//   is_active: unchanged true -> true (fresh -> fresh)
//   txn_count_7d: became_defaulted 12.0 -> 0.0 (fresh -> stale)
```

## Change kinds

Both sides are judged by the serving rules — future values
invisible, exactly one TTL old still fresh, a derived feature
inherits its inputs — so the values compared are exactly the vector
entries at the two instants, defaults included. The kind is judged
on status as well as value:

| Kind | Meaning |
| --- | --- |
| `unchanged` | fresh at both instants, same served value. A same-value refresh is still `unchanged`, with `refreshed` set and the newer event time named |
| `value_changed` | fresh at both instants, different values. Numeric entries carry the signed `numeric_delta` |
| `became_observed` | a substitute (stale/missing/unavailable) then, a real value now |
| `became_defaulted` | a real value then, a substitute now — the value aged out, an input went stale, or a transformation broke. This is the change that silently degrades a prediction |
| `still_defaulted` | a substitute at both instants. The reason may still have moved (missing turning stale when a late value lands already aged out); `before_status`/`after_status` and `status_changed` name it |

Two consequences are deliberate:

- **A default equal to the observed value still counts.** Fresh `0`
  becoming the default `0` is `became_defaulted` with
  `served_value_changed: false` — what the model saw stopped being
  data even though the number did not move.
- **`still_defaulted` is not a change.** The model saw the same
  default at both ends, so it does not count in `changed_count`
  and does not trip the CLI gate. `changed` means a new observed
  value, or an entry crossing between data and substitute in
  either direction.

`numeric_delta` is present only when both served values are
observed numbers; against a default it is `null`, because a delta
against a substitute would dress it up as a measurement. Absent
facts render as JSON `null`, never omitted — a missing side's event
time included.

## Instants

`from` and `to` are both required everywhere (library arguments,
CLI `--from`/`--to`, HTTP `from`/`to`): a comparison against a
silently-defaulted "now" would move every time it ran and not say
which now it meant. `from` after `to` is refused (CLI exit 2, HTTP
400), never silently swapped — before/after is the meaning of the
report. Equal instants are allowed and report no changes, the
sanity check that the comparison itself is sound. Both reads are
point-in-time, so a value recorded after `to` is invisible to both
sides and cannot leak into the comparison.

An unknown entity diffs as `still_defaulted` everywhere, exactly as
it would serve at both instants. An unknown feature, a duplicate
name, an empty list or an unpublished view pin is an error — a diff
of a typo must not read as "nothing changed". A deprecated
feature's entries still diff and are flagged `deprecated`;
retirement stops new data, not comparing.

## Surfaces

One JSON shape everywhere, summary first (`changed_count`,
`unchanged`, `became_defaulted`, `became_observed`) so a consumer
sees whether anything became a substitute before reading entries:

- Library: `diff(entity, names, from, to)`,
  `diff(entity, view, from, to)`, `diff(entity, viewName, version,
  from, to)`.
- CLI: `diff --entity id (--features a,b,c | --view churn@v1)
  --from instant --to instant [--fail-on-change]`. The gate exits
  1 when any entry changed; the diff still prints, so the job sees
  what moved. A snapshot holds no derived features, so CLI entries
  are raw.
- HTTP: `GET /entities/{id}/diff?names=a,b&from=…&to=…` and
  `GET /entities/{id}/views/{name}/diff?version=1&from=…&to=…`
  (omitting `version` diffs the latest and names it). Derived
  entries inherit their inputs' judgement, so an input ageing out
  defaults the derived entry in the diff exactly as in serving.
