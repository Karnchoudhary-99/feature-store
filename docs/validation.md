# Value validation

Type checking alone does not keep bad data out of a model: a
`score` of `7.5` is a perfectly good number and a perfectly bad
probability, and a `plan` of `"enterprise"` is a fine string for a
product that only sells three plans. A feature definition can
therefore declare its **value domain** (`ValueConstraints`), and the
store enforces it everywhere a value enters or is produced.

## Declaring a domain

```java
store.register(new FeatureDef("score", FeatureType.NUMERIC, 0,
        ValueConstraints.range(0.0, 1.0)));          // inclusive bounds
store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
        ValueConstraints.atLeast(0)));               // open-ended
store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free",
        ValueConstraints.allowed("free", "pro", "team")));
```

- Numeric features take a range (`range`, `atLeast`, `atMost`);
  either bound may be open. Bounds are **inclusive** and must be
  finite, with `min <= max`.
- Categorical features take an allowed-value set (at least one
  non-blank value, kept sorted so renderings are deterministic).
- Boolean features take no constraints — the domain is already
  exactly two values.
- The **default must satisfy its own domain**: a default outside it
  would serve precisely the value ingestion rejects, so the
  definition itself is refused.
- Definitions stay immutable, so a domain cannot be widened later
  under a model that pinned the old one. A genuinely new domain is a
  new feature (or a new view version naming it).

From the shell, the same declaration is flags on `register`:

```bash
feature-store register --store store.jsonl --name score \
    --type numeric --default 0 --min 0 --max 1
feature-store register --store store.jsonl --name plan \
    --type categorical --default free --allowed free,pro,team
```

## Where the domain is enforced

One rule, every entry point — the check lives in the definition, so
no surface can forget it:

- **Single ingest** (library, CLI `ingest`, `POST /ingest`): an
  out-of-domain value is rejected with the feature, the value and
  the declared domain in the message, and **nothing is recorded** —
  a rejected overwrite keeps the previous value, and a rejected
  first write leaves the entity unknown, so serving defaults
  visibly instead of inventing history.
- **Batch ingest** (CSV/JSONL, library/CLI/HTTP): an out-of-domain
  row is a per-row error with its line number, exactly like a
  wrong-typed row. Good rows around it still land, so a backfill can
  be fixed and replayed.
- **Derived features**: a computed result outside the declared
  domain is unavailable, so vector assembly substitutes the default
  and names the entry as defaulted — the same treatment as a
  throwing transformation. Training reads (`vectorAsOf`) agree, so
  the two sides cannot skew on bad input data.
- **Snapshot restore**: constraints are stored with the definition
  (optional `min`/`max`/`allowed` fields, written only when
  declared, so pre-constraint snapshots load unchanged), and a
  snapshot whose stored values violate the declared domain refuses
  to restore whole, naming the line.

## Seeing the domain

Discovery surfaces report the domain next to the type:
`GET /features/{name}` and the CLI `features` command carry a
`constraints` object (`{"min":0,"max":1}` or
`{"allowed":["free","pro","team"]}`), or `null` when the feature is
unconstrained — a consumer can tell "any number" from "a probability"
without reading the registration code.
