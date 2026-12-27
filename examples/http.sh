#!/usr/bin/env bash
# HTTP serving API examples. Start a server first (the demo binds an
# ephemeral loopback port; for these examples run your own on 8080),
# then walk the routes:
set -euo pipefail
BASE="${BASE:-http://127.0.0.1:8080}"

# Liveness + registry sizes
curl -s "$BASE/health"; echo

# What is registered? Derived features carry their inputs.
curl -s "$BASE/features"; echo
curl -s "$BASE/features/avg_txn_value"; echo

# Published views: latest, and one exact pinned version.
curl -s "$BASE/views/churn"; echo
curl -s "$BASE/views/churn/v1"; echo

# Serve a pinned vector point-in-time (what the model saw then),
# with defaulted entries named.
curl -s "$BASE/entities/user-42/views/churn?version=1&at=2026-12-20T00:00:00Z"; echo

# Serve an ad-hoc feature list; omit at= to serve "now".
curl -s "$BASE/entities/user-42/features?names=plan,txn_count_7d,avg_txn_value&at=2026-12-05T00:00:00Z"; echo

# Ingest one row, then serve it back.
curl -s -X POST "$BASE/ingest" -H 'Content-Type: application/json' \
  -d '{"entity_id":"user-43","feature":"plan","value":"team","event_time":"2026-12-19T00:00:00Z"}'; echo
curl -s "$BASE/entities/user-43/features?names=plan&at=2026-12-20T00:00:00Z"; echo

# Freshness: per-feature staleness/coverage across all entities,
# whole store, one feature, and scoped to a pinned view.
curl -s "$BASE/freshness?at=2026-12-20T00:00:00Z"; echo
curl -s "$BASE/freshness/txn_count_7d?at=2026-12-20T00:00:00Z"; echo
curl -s "$BASE/freshness?view=churn&version=1&at=2026-12-20T00:00:00Z"; echo

# Distribution over a window, and drift between two windows:
# whole store, one feature, and scoped to a pinned view. Window
# bounds are required; an empty window reads INSUFFICIENT_DATA.
curl -s "$BASE/distribution?from=2026-12-01T00:00:00Z&to=2026-12-20T00:00:00Z"; echo
curl -s "$BASE/distribution/plan?from=2026-12-01T00:00:00Z&to=2026-12-20T00:00:00Z"; echo
curl -s "$BASE/drift?baseline_from=2026-12-01T00:00:00Z&baseline_to=2026-12-10T00:00:00Z&current_from=2026-12-10T00:00:00Z&current_to=2026-12-20T00:00:00Z"; echo
curl -s "$BASE/drift/txn_count_7d?baseline_from=2026-12-01T00:00:00Z&baseline_to=2026-12-10T00:00:00Z&current_from=2026-12-10T00:00:00Z&current_to=2026-12-20T00:00:00Z"; echo
curl -s "$BASE/drift?view=churn&version=1&baseline_from=2026-12-01T00:00:00Z&baseline_to=2026-12-10T00:00:00Z&current_from=2026-12-10T00:00:00Z&current_to=2026-12-20T00:00:00Z"; echo

# Batch ingest: good rows land, bad rows are reported by line.
curl -s -X POST "$BASE/ingest/batch?format=jsonl" -H 'Content-Type: application/x-ndjson' \
  --data-binary @examples/batch.jsonl; echo
curl -s -X POST "$BASE/ingest/batch?format=csv" -H 'Content-Type: text/csv' \
  --data-binary @examples/batch.csv; echo

# Lineage: what avg_txn_value reads, and what a change to the raw
# txn_count_7d would touch downstream.
curl -s "$BASE/features/avg_txn_value/lineage"; echo
curl -s "$BASE/features/txn_count_7d/lineage"; echo

# Deprecation is discovery-only over HTTP: the feature carries
# "deprecated" plus the deprecation object (reason, replacement,
# deprecated_at), or null when active. Retiring a feature goes
# through the library or CLI, never an unauthenticated route.
curl -s "$BASE/features/txn_count_7d"; echo
curl -s "$BASE/deprecated"; echo

# Batch scoring: POST the cohort (one entity id per line) against a
# pinned view; the coverage summary leads the response. names=a,b
# scores an ad-hoc feature list instead of a view.
curl -s -X POST "$BASE/batch-score?view=churn&version=1&at=2026-12-05T00:00:00Z" \
  -H 'Content-Type: text/plain' --data-binary @examples/entities.txt; echo

# Serving explanation: why that vector holds what it holds — every
# entry's status, event, age and TTL, derived inputs nested. Same
# JSON shape as the CLI explain command.
curl -s "$BASE/entities/user-42/views/churn/explain?version=1&at=2026-12-20T00:00:00Z"; echo
curl -s "$BASE/entities/user-42/explain?names=plan,avg_txn_value&at=2026-12-20T00:00:00Z"; echo

# Expiry forecast: which fresh values stop being fresh inside the
# horizon if nothing new is ingested — derived entries name the
# limiting raw input to refresh first. Same JSON shape as the CLI.
curl -s "$BASE/expiry?within_days=5&at=2026-12-07T00:00:00Z"; echo
curl -s "$BASE/expiry/avg_txn_value?within_hours=120&at=2026-12-07T00:00:00Z"; echo

# Availability over a window: entity-time partition and outage
# gaps per feature, derived inheriting its inputs' windows. Same
# JSON shape as the CLI availability command.
curl -s "$BASE/availability?from=2026-12-01T00:00:00Z&to=2026-12-15T00:00:00Z"; echo
curl -s "$BASE/availability/avg_txn_value?from=2026-12-01T00:00:00Z&to=2026-12-15T00:00:00Z"; echo

# Timeline: one entity's observed history for one feature, oldest
# first — serving spans, fresh_through and stale gaps. The derived
# avg_txn_value timeline is reconstructed from its inputs. Same
# JSON shape as the CLI timeline command.
curl -s "$BASE/entities/user-42/timeline?feature=spend_7d"; echo
curl -s "$BASE/entities/user-42/timeline?feature=avg_txn_value&limit=5"; echo

# Vector diff: what changed in user-42's inputs between Dec 6 and
# Dec 21 — txn_count_7d and the derived avg became substitutes,
# plan became observed. Both instants required. Same JSON shape
# as the CLI diff command.
curl -s "$BASE/entities/user-42/diff?names=txn_count_7d,plan,avg_txn_value&from=2026-12-06T00:00:00Z&to=2026-12-21T00:00:00Z"; echo
curl -s "$BASE/entities/user-42/views/churn/diff?version=2&from=2026-12-06T00:00:00Z&to=2026-12-21T00:00:00Z"; echo

# Correlation: how numeric features move together across entities
# at one instant, strongest pair first, plan/is_active named as
# skipped; and one pair on its own. Same JSON shape as the CLI
# correlation command.
curl -s "$BASE/correlation?at=2026-12-05T00:00:00Z"; echo
curl -s "$BASE/correlation/pair?a=txn_count_7d&b=spend_7d&at=2026-12-05T00:00:00Z"; echo

# Audit history: read-only, same filters and shape as the CLI.
# since is the polling read — store last_sequence, ask for newer.
curl -s "$BASE/audit?limit=5"; echo
curl -s "$BASE/audit?action=batch-ingested"; echo
