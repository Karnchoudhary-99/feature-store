# Offline export: training sets without leakage

The offline side of the store answers one question: *given these
labelled observations, what features would the model have seen at the
moment each label was observed?* Getting that wrong — joining the
latest feature values onto old labels — is label leakage, and it
inflates offline metrics in exactly the way production then punishes.

## Building a set

```java
TrainingSet set = store.trainingSet("churn", 2, List.of(
        new LabelledExample("user-42", Instant.parse("2026-12-06T00:00:00Z"), false),
        new LabelledExample("user-42", Instant.parse("2026-12-21T00:00:00Z"), true)));
```

- The view is **pinned** (`churn@v2`): the set records `viewId`, and an
  unpublished name or version throws instead of silently training on a
  different feature contract. An ad-hoc feature list and a `FeatureView`
  object are also accepted.
- Each row is assembled by the **same code path as online serving**,
  read as of the label's event time. Events after that instant are
  never visible, and the feature TTL is applied *as of that instant* —
  a value already stale when the label was observed defaults, even if a
  fresher one arrived later.
- Rows keep the order of the examples, and the same entity may appear
  many times at different label times.
- An entity the store has never seen still gets a row, with every
  feature defaulted. Dropping it would quietly change the label
  distribution; keeping it, marked, lets the training job decide.
- Labels are finite numbers, booleans, or strings. Anything else (and
  blank entity ids, duplicate/unknown features) is rejected up front.

## Knowing how much of the set is real

A feature defaulted in most rows is barely training data. The set
reports it plainly:

```java
set.defaultedCounts();      // per feature, in view order
set.defaultRate("plan");    // 0.0–1.0
set.fullyObservedRows();    // rows with no defaulted entry at all
```

## Export formats

`TrainingSetExport.toCsv(set)` and `.toJsonl(set)` render the same
columns in the same order:

```
entity_id,event_time,label,plan,is_active,txn_count_7d,defaulted_features
user-42,2026-12-06T00:00:00Z,false,free,true,12,
user-42,2026-12-21T00:00:00Z,true,pro,true,0,txn_count_7d
user-99,2026-12-06T00:00:00Z,true,free,false,0,plan;is_active;txn_count_7d
```

`defaulted_features` names the entries that are declared defaults
rather than observations (`;`-joined in CSV, a JSON array in JSONL,
empty when the row was fully observed). The marker survives the file
boundary on purpose: a training job can filter or down-weight rows
that were mostly substitutes, instead of the export pretending every
value was real. CSV fields are quoted only when they need it (commas,
quotes, newlines); JSONL values are natively typed and strings are
escaped. Integral numbers render without a trailing `.0`.
