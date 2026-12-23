# Batch ingestion

Backfills and pipeline loads arrive as files, not one call per value.
The store ingests CSV and JSONL batches directly, with the same type
checks and history semantics as single ingestion: out-of-order rows
land at their event time, and a second row for the exact same
(entity, feature, instant) replaces the first.

## CSV

```csv
entity_id,feature,value,event_time
user-42,plan,free,2026-12-01T00:00:00Z
user-42,txn_count_7d,12,2026-12-03T00:00:00Z
user-42,plan,"pro, annual",2026-12-11T00:00:00Z
```

```java
BatchIngestResult result = store.ingestCsv(csvText);
// or from a file: store.ingestCsv(Files.newBufferedReader(path))
```

- The header must name exactly `entity_id,feature,value,event_time`,
  in any order. A missing, unknown, or duplicated column is a
  file-level error and throws — no row could be read safely.
- Fields follow RFC 4180 quoting: `"pro, annual"` carries a comma,
  `""` inside a quoted field is a literal quote. One record per
  line; quoted fields do not span lines.
- See [examples/batch.csv](../examples/batch.csv) (its last row is
  deliberately bad, to show the error report).

## JSONL

One flat JSON object per line:

```json
{"entity_id":"user-42","feature":"txn_count_7d","value":12,"event_time":"2026-12-03T00:00:00Z"}
{"entity_id":"user-42","feature":"is_active","value":true,"event_time":"2026-12-03T00:00:00Z"}
```

```java
BatchIngestResult result = store.ingestJsonl(jsonlText);
```

- Keys must be exactly `entity_id`, `feature`, `value`,
  `event_time`. A missing or unknown (typo'd) key rejects the row.
- Values may be natively typed or strings (`"value":"12"` reads the
  same as `"value":12` for a numeric feature). Nested objects and
  arrays reject the row — a feature row is flat.
- See [examples/batch.jsonl](../examples/batch.jsonl).

## Values and times

`value` is always read against the feature's registered type:

| Feature type | Accepted |
|---|---|
| `NUMERIC` | a number, or a numeric string; must be finite |
| `BOOLEAN` | `true`/`false` (any case), native or string |
| `CATEGORICAL` | a non-blank string |

`event_time` is an ISO-8601 instant (`2026-12-01T00:00:00Z`) or epoch
seconds, as a string or (JSONL) a number.

## Partial failure is the point

Batch ingestion is deliberately **not** all-or-nothing: one malformed
row must not lose a whole backfill. Good rows land; every rejected
row comes back in the result:

```java
System.out.println(result.summary());          // ingested 98/100 rows (2 rejected)
for (BatchIngestResult.RowError error : result.errors()) {
    System.out.println("line " + error.line() + ": " + error.message());
    // error.raw() is the row exactly as it appeared, for fix-and-replay
}
```

Line numbers are 1-based over the whole input (for CSV the header is
line 1, so the first data row is line 2). Blank lines are skipped and
do not count as rows. Replaying a fixed file is safe: rows that
already landed replace themselves at the same instant.
