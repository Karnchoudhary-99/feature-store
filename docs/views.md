# Feature views

A **feature view** is a named, versioned, ordered set of features —
the contract a model pins to. The model records a pin like
`churn@v1`; serving and training both resolve that exact version, so
publishing a newer version can never change what an already-deployed
model is fed.

## Publishing

```java
store.registerView(new FeatureView("churn", 1,
        List.of("plan", "is_active"), "features the churn model was trained on"));
store.registerView(new FeatureView("churn", 2,
        List.of("plan", "is_active", "txn_count_7d")));
```

Rules, all enforced at registration:

- View and feature names are slugs (`[a-z][a-z0-9_]*`); a view needs
  at least one feature and may not repeat one.
- Every feature a view names must already be registered. A view may
  not promise a feature the store cannot serve; a refused view leaves
  no trace in the registry.
- Versions are **append-only**: a new version must be higher than
  every existing version of the name. Rewriting a published version —
  or backfilling an older one underneath pinned consumers — throws.
  Gaps are allowed (`v1`, then `v3`); the next publish just has to
  move forward.

## Serving and training from a pin

```java
FeatureVector served = store.vector("user-42", "churn", 1, now);
FeatureVector row    = store.vectorAsOf("user-42", "churn", 1, labelTime);
```

Both resolve the pinned version and run the identical assembly path
as the plain list form: view order is vector order, missing or stale
entries fall back to the feature's declared default and are named in
`vector.defaulted()`, and `vectorAsOf` reads every feature as of the
label instant so a training row cannot leak the future. An
unpublished name or version throws and lists the published versions —
silently serving some other feature set is the one failure a pin
exists to prevent.

`store.view(name)` returns the newest version (for new consumers),
`store.view(name, version)` the exact pin, and `viewNames()` /
`viewVersions(name)` / `views(name)` enumerate the registry.

## Evolving a view: the diff

`v1.diffTo(v2)` reports `added`, `removed`, `kept`, whether the kept
features were `reordered`, and whether the move is `breaking` for a
consumer that reads the vector positionally:

| Change | Breaking? | Why |
| --- | --- | --- |
| Pure append (`[a, b]` → `[a, b, c]`) | No | The old list survives as a prefix; every slot a pinned model reads keeps its meaning. |
| Identical list | No | Nothing moves. |
| Insert in the middle | Yes | Every slot after the insert shifts. |
| Remove a feature | Yes | A slot the model reads disappears (and later slots shift). |
| Reorder | Yes | Values land in the wrong slots, silently. |

So the safe evolution path is: append for compatible growth, and
treat anything else as a new contract that consumers adopt
deliberately — check `diff.breaking()` before publishing, not after a
model starts scoring garbage.
