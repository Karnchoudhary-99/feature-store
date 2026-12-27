# Feature timeline

One entity's observed history for one feature, oldest first: every
value serving could ever have returned, when each one stopped
serving, and the stale gaps in between. Where the
[explanation](explain.md) says why a vector held what it held at
one instant, a timeline shows the whole sequence without opening a
snapshot file.

```java
FeatureTimeline timeline = store.timeline("user-42", "spend_7d");
timeline.summary();
// timeline user-42/spend_7d: 2 of 2 observed value(s), total stale gap PT144H
//   2026-12-03T00:00:00Z = 120.0, fresh through 2026-12-10T00:00:00Z,
//       superseded 2026-12-16T00:00:00Z, stale gap PT144H before the next value
//   2026-12-16T00:00:00Z = 300.0, fresh through 2026-12-23T00:00:00Z,
//       newest observed
```

## Entries

Only **observed** values are entries. A default is never an entry:
a stretch with no entry serving is exactly the stretch serving
substituted the default, and inventing entries for it would make
substitutes look like data. An unknown entity therefore has an
empty timeline, exactly as it serves fully defaulted; an unknown
feature is an error (CLI exit 2, HTTP 404), never an empty timeline
that reads as "no data". A deprecated feature's timeline still
reads — retirement stops new data, not history — and is flagged
`deprecated`.

Each entry carries two different end instants:

| Field | Meaning |
| --- | --- |
| `event_time` | when the value was recorded (derived: the input change that produced it) |
| `value` | the observed value, never a substitute |
| `next_event_time` | when a newer value (raw) or an input change (derived) supersedes it; at that instant the newer state already serves, so the entry serves on `[event_time, next_event_time)`; `null` for the newest |
| `fresh_through` | the last instant the value is still inside its TTL — serving at exactly `fresh_through` still returns it, as everywhere in this store; `null` when no TTL ever ages it out |
| `stale_gap_after_seconds` | stale time between ageing out and the next value arriving; zero when refreshed while fresh |

When `next_event_time` lands after `fresh_through`, the gap
between them is stale time the timeline states instead of papering
over; `total_stale_gap_seconds` sums it over the returned entries.
A same-value refresh is still an entry, because it extends
`fresh_through`. `servingAt(instant)` on the library result is
judged by the same rules as `asOf`, so the two agree instant by
instant, boundaries included.

## Window and limit

`timeline(entity, feature, from, to, limit)` selects entries by
**event time** in `[from, to)`; either bound may be null
(unbounded). An entry that started serving before `from` is not
repeated inside the window. A positive `limit` keeps only the
newest entries; `total_matching` still counts every entry the
window matched and `truncated` says whether any were dropped, so
truncation is stated, never silent. `from >= to` and a negative
limit are refused.

## Derived features

A derived feature has no stored history, so its timeline is
reconstructed from the only instants its served value can change:
event times of its transitive raw inputs for that entity. At each
such instant the feature is judged by the explanation path — the
same rules as serving — and an entry is kept exactly when serving
would have returned a computed value then. A change point where an
input is missing/stale or the transformation fails keeps no entry,
but still ends the previous entry's serving span
(`next_event_time`), so the timeline never claims a value serving
had already stopped returning. `fresh_through` is the limiting
input's expiry, inherited as in explanation; a same-value
recomputation is kept as a refresh.

## Surfaces

One shared JSON shape (`TimelineJson`) over:

- **Library** — `store.timeline(entity, feature)` and the
  window/limit form above.
- **CLI** — `timeline --entity id --feature name [--from instant]
  [--to instant] [--limit N]`. A snapshot holds no derived
  features (transformations are code), so entries here are raw.
- **HTTP** — `GET /entities/{id}/timeline?feature=name&from=…&to=…&limit=…`,
  derived features included. `feature` is required; an unknown
  feature is a 404, bad bounds/limit a 400.

Absent facts render as JSON `null`, never omitted: an unbounded
window side, the newest entry's `next_event_time`, and a no-TTL
entry's `fresh_through`.
