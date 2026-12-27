#!/usr/bin/env bash
# Snapshot CLI end to end, against a throwaway store.
# Build once, then every command is a plain java invocation:
#   gradle classes && bash examples/cli.sh
# (or one command at a time: gradle cli --args="help")
set -euo pipefail
cd "$(dirname "$0")/.."
CP="${CP:-build/classes/java/main}"
STORE="$(mktemp -d)/store.jsonl"
cli() { java -cp "$CP" com.karn.featurestore.FeatureStoreCli "$@"; }

cli init --store "$STORE"
# Declared value domains: an unlisted plan or a negative count is
# rejected at ingest, never served.
cli register --store "$STORE" --name plan --type categorical --default free \
  --allowed free,pro,team
cli register --store "$STORE" --name txn_count_7d --type numeric --default 0 --ttl-days 7 \
  --min 0
cli view --store "$STORE" --name churn --version 1 \
  --features plan,txn_count_7d \
  --description "features the churn model was trained on"

cli ingest --store "$STORE" --entity user-42 --feature plan --value free \
  --at 2026-12-01T00:00:00Z
cli ingest --store "$STORE" --entity user-42 --feature plan --value pro \
  --at 2026-12-11T00:00:00Z
cli ingest --store "$STORE" --entity user-42 --feature txn_count_7d --value 12 \
  --at 2026-12-03T00:00:00Z

# Serve the pinned view on Dec 12: txn_count_7d is 9 days old, past
# its 7-day TTL, so it comes back defaulted — and named as such.
cli serve --store "$STORE" --entity user-42 --view churn@v1 \
  --at 2026-12-12T00:00:00Z

# The same vector point-in-time on Dec 5 (what a training row saw):
# plan was not pro yet, the txn count was fresh.
cli serve --store "$STORE" --entity user-42 --view churn@v1 \
  --at 2026-12-05T00:00:00Z

# Batch ingest: one bad row is reported by line, the good row lands,
# and the exit code is 1 so a script notices.
BATCH="$(mktemp --suffix=.csv)"
cat > "$BATCH" <<'CSV'
entity_id,feature,value,event_time
user-7,plan,team,2026-12-11T00:00:00Z
user-7,txn_count_7d,many,2026-12-11T00:00:00Z
CSV
cli ingest-batch --store "$STORE" --file "$BATCH" || echo "(exit $? — rejected rows reported above)"

# Freshness with a cron-style alert threshold: txn_count_7d is below
# 90% fresh, so this exits 1 and names it in "alerts".
cli freshness --store "$STORE" --at 2026-12-12T00:00:00Z --min-fresh-rate 0.9 \
  || echo "(exit $? — freshness alert)"

# Training-set export: labels joined point-in-time to the pinned
# view. The Dec 5 row sees plan=free and a fresh txn count (pro only
# exists from Dec 11); the Dec 21 row sees pro with the txn count
# stale-defaulted and named; user-99 was never ingested, so every
# entry defaults — visibly, in defaulted_features.
TRAIN="$(mktemp --suffix=.csv)"
cli training-set --store "$STORE" --labels examples/labels.csv \
  --view churn@v1 --out "$TRAIN" --force
cat "$TRAIN"

# Distribution over the first half of December, then drift into the
# second half with a cron-style PSI alert: plan moved free -> pro/team
# and txn_count_7d has no current observations at all, which alerts
# as insufficient data instead of reading stable.
cli distribution --store "$STORE" --view churn@v1 \
  --from 2026-12-01T00:00:00Z --to 2026-12-11T00:00:00Z
cli drift --store "$STORE" --view churn@v1 \
  --baseline-from 2026-12-01T00:00:00Z --baseline-to 2026-12-11T00:00:00Z \
  --current-from 2026-12-11T00:00:00Z --current-to 2027-01-01T00:00:00Z \
  --min-psi 0.25 || echo "(exit $? — drift alert)"

# Retention compaction: drop history older than Dec 12, keeping the
# value each feature held then (the free plan drops behind the pro
# anchor) — serving at/after Dec 12 is unchanged.
cli compact --store "$STORE" --before 2026-12-12T00:00:00Z
cli serve --store "$STORE" --entity user-42 --view churn@v1 \
  --at 2026-12-12T00:00:00Z

# Right to be forgotten: erase user-7 entirely. Repeating the
# erasure reports existed=false and still exits 0.
cli erase --store "$STORE" --entity user-7
cli erase --store "$STORE" --entity user-7

# Lineage: which view versions a change to txn_count_7d affects
# (dependents are empty in a snapshot — derived features are code).
cli lineage --store "$STORE" --feature txn_count_7d

# Deprecation: retire txn_count_7d in favour of a 28-day window.
# Ingestion is refused with the reason and replacement, the pinned
# churn@v1 keeps serving from history, and a mistaken retirement
# can be reactivated — then retired for real.
cli register --store "$STORE" --name txn_count_28d --type numeric --default 0 \
  --ttl-days 28 --min 0
cli deprecate --store "$STORE" --feature txn_count_7d \
  --reason "superseded by the 28-day window" \
  --replacement txn_count_28d --at 2026-12-20T00:00:00Z
cli features --store "$STORE"
cli deprecated --store "$STORE"
cli ingest --store "$STORE" --entity user-42 --feature txn_count_7d --value 9 \
  --at 2026-12-20T00:00:00Z || echo "(exit $? — deprecated feature refused)"
cli serve --store "$STORE" --entity user-42 --view churn@v1 \
  --at 2026-12-05T00:00:00Z
cli reactivate --store "$STORE" --feature txn_count_7d
cli deprecate --store "$STORE" --feature txn_count_7d \
  --reason "superseded by the 28-day window" \
  --replacement txn_count_28d --at 2026-12-21T00:00:00Z

# Batch scoring: the whole cohort against the pinned churn@v1 at
# one instant. The coverage summary leads the output; ghost scores
# as a fully defaulted row. At Dec 5 nobody is fully observed any
# more — compaction dropped the pre-Dec-12 plan history and user-7
# was erased — so the gate run exits 1; the rows still print, each
# naming exactly which entries are substitutes.
cli batch-score --store "$STORE" --entities-file examples/entities.txt \
  --view churn@v1 --at 2026-12-05T00:00:00Z
cli batch-score --store "$STORE" --entities user-42,user-7,ghost \
  --view churn@v1 --at 2026-12-05T00:00:00Z \
  --min-fully-observed-rate 0.9 || echo "(exit $? — coverage gate)"

# Serving explanation: why the pinned vector holds what it holds —
# every entry's status, event, age and TTL. The gate run refuses
# (exit 1) because a substitute is in the vector, and still prints
# exactly which entry defaulted and why.
cli explain --store "$STORE" --entity user-42 --view churn@v1 \
  --at 2026-12-21T00:00:00Z
cli explain --store "$STORE" --entity user-42 --view churn@v1 \
  --at 2026-12-21T00:00:00Z --require-fully-observed \
  || echo "(exit $? — not fully observed)"

# Expiry forecast: which fresh values stop being fresh in the next
# five days if nothing new lands. The horizon is required, never
# defaulted; the gate run exits 1 because projected coverage decays
# below the floor, and still prints who expires and when.
cli expiry --store "$STORE" --view churn@v1 --within-days 5 \
  --at 2026-12-07T00:00:00Z
cli expiry --store "$STORE" --view churn@v1 --within-days 5 \
  --at 2026-12-07T00:00:00Z --min-projected-fresh-rate 0.9 \
  || echo "(exit $? — projected coverage gate)"

# Availability: how available the pinned view was over Dec 1-15 —
# freshness integrated over the window, so the days before the
# values landed and after they aged out count as gaps. Both bounds
# required; the gate run exits 1 below 90% and still prints.
cli availability --store "$STORE" --view churn@v1 \
  --from 2026-12-01T00:00:00Z --to 2026-12-15T00:00:00Z
cli availability --store "$STORE" --view churn@v1 \
  --from 2026-12-01T00:00:00Z --to 2026-12-15T00:00:00Z \
  --min-availability-rate 0.9 || echo "(exit $? — availability gate)"

# Timeline: user-42's observed txn_count_7d history, oldest first.
# Compaction kept the Dec 3 value as its anchor; it aged out Dec 10
# and nothing refreshed it (the feature is retired), so the entry
# names its fresh_through and no successor. --limit keeps the
# newest entries and states any truncation.
cli timeline --store "$STORE" --entity user-42 --feature txn_count_7d
cli timeline --store "$STORE" --entity user-42 --feature plan --limit 1

# Vector diff: what changed in user-42's pinned churn@v1 inputs
# between Dec 6 and Dec 21 — plan became observed (compaction
# dropped its free anchor, so Dec 6 now reads missing) and
# txn_count_7d became a substitute when it aged out. Both instants required; the gate run
# exits 1 because entries changed, and still prints the diff.
cli diff --store "$STORE" --entity user-42 --view churn@v1 \
  --from 2026-12-06T00:00:00Z --to 2026-12-21T00:00:00Z
cli diff --store "$STORE" --entity user-42 --view churn@v1 \
  --from 2026-12-06T00:00:00Z --to 2026-12-21T00:00:00Z \
  --fail-on-change || echo "(exit $? — inputs changed gate)"

# Correlation: how the numeric features move together across
# entities. Only user-42 ever had a txn count and nobody has a
# 28-day count yet, so the one pair is insufficient_data — stated
# with null coefficients, never 0 — plan is named as skipped, and
# the redundancy gate passes because undefined is not redundant.
cli correlation --store "$STORE" --at 2026-12-05T00:00:00Z
cli correlation --store "$STORE" --pair txn_count_7d,txn_count_28d \
  --at 2026-12-05T00:00:00Z --max-abs-pearson 0.9

# Cohort search: who is actually a fresh txn reporter on Dec 5?
# user-42's count (12, ingested Dec 3) is fresh then; the same
# search on Dec 12 finds nobody — the count aged out, and a
# defaulted entity is excluded, never matched on the default 0 —
# so the fail-if-empty gate exits 1 and still prints the counts.
cli cohort --store "$STORE" --where 'txn_count_7d:gte:1' \
  --at 2026-12-05T00:00:00Z
cli cohort --store "$STORE" --where 'txn_count_7d:eq:0' \
  --at 2026-12-12T00:00:00Z --fail-if-empty \
  || echo "(exit $? — empty cohort gate)"

cli stats --store "$STORE"

# Audit history: every successful mutation the commands above made,
# oldest first. Filters combine; the refused ingest is absent
# because it changed nothing, and no event carries an entity id.
cli audit --store "$STORE" --limit 5
cli audit --store "$STORE" --action feature-deprecated
cli audit --store "$STORE" --subject churn@v1
