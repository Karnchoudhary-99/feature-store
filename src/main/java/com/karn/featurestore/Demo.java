package com.karn.featurestore;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Runnable demo: one user, three features, and the two questions a
 * feature store exists to answer — "what do we serve now?" and "what
 * would the model have seen then?".
 */
public final class Demo {

    public static void main(String[] args) {
        Instant dec1 = Instant.parse("2026-12-01T00:00:00Z");
        FeatureStore store = new FeatureStore();
        // Declared value domains: a negative transaction count or an
        // unlisted plan is rejected at ingest, never served.
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7), ValueConstraints.atLeast(0)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free",
                ValueConstraints.allowed("free", "pro", "team")));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        // Derived, never ingested: computed from its inputs at read
        // time, online and point-in-time through the same path.
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("is_high_value", FeatureType.BOOLEAN, false),
                List.of("avg_txn_value"),
                Transformations.isAtLeast("avg_txn_value", 50)));

        store.ingest("user-42", "plan", "free", dec1);
        store.ingest("user-42", "txn_count_7d", 12, dec1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "spend_7d", 120, dec1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "is_active", true, dec1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "plan", "pro", dec1.plus(Duration.ofDays(10)));

        List<String> features = List.of("txn_count_7d", "plan", "is_active");

        // The churn model pins churn@v1; v2 appends a feature later.
        store.registerView(new FeatureView("churn", 1, List.of("plan", "is_active"),
                "features the churn model was trained on"));
        store.registerView(new FeatureView("churn", 2, List.of("plan", "is_active", "txn_count_7d")));

        Instant dec5 = dec1.plus(Duration.ofDays(5));
        System.out.println("Training row as of 2026-12-05 (point-in-time, no leakage):");
        for (String feature : features) {
            System.out.println("  " + feature + " = "
                    + store.asOf("user-42", feature, dec5).map(FeatureValue::value).orElse("(default)"));
        }

        FeatureViewDiff diff = store.view("churn", 1).orElseThrow()
                .diffTo(store.view("churn", 2).orElseThrow());
        System.out.println("View churn@v1 -> churn@v2: added " + diff.added()
                + ", removed " + diff.removed() + ", breaking=" + diff.breaking()
                + " (pure append, pinned models keep their slots)");

        Instant dec20 = dec1.plus(Duration.ofDays(20));
        FeatureVector served = store.vector("user-42", features, dec20);
        System.out.println("Served vector on 2026-12-20 (txn_count_7d is stale, defaulted):");
        served.values().forEach((name, value) -> System.out.println(
                "  " + name + " = " + value + (served.wasDefaulted(name) ? "  (default)" : "")));

        FeatureVector pinned = store.vector("user-42", "churn", 1, dec20);
        System.out.println("Pinned churn@v1 vector on 2026-12-20 (v2 exists, v1 unchanged):");
        pinned.values().forEach((name, value) -> System.out.println(
                "  " + name + " = " + value + (pinned.wasDefaulted(name) ? "  (default)" : "")));

        // A backfill arrives as CSV; bad rows — wrong type, and a plan
        // outside the declared domain — are reported, not fatal. The
        // good rows around them still land.
        BatchIngestResult batch = store.ingestCsv("""
                entity_id,feature,value,event_time
                user-43,plan,free,2026-12-01T00:00:00Z
                user-43,txn_count_7d,many,2026-12-03T00:00:00Z
                user-43,plan,enterprise,2026-12-03T00:00:00Z
                user-43,is_active,true,2026-12-03T00:00:00Z
                """);
        System.out.println("CSV backfill: " + batch.summary());
        batch.errors().forEach(error -> System.out.println(
                "  line " + error.line() + " rejected: " + error.message()));
        System.out.println("  user-43 plan = "
                + store.latest("user-43", "plan").map(FeatureValue::value).orElse("(none)"));
        // Offline export: labels joined to the features that were true
        // when each label was observed — the Dec 11 plan upgrade cannot
        // leak into the Dec 6 row, and the unknown user is defaulted,
        // visibly, instead of dropped.
        TrainingSet training = store.trainingSet("churn", 2, List.of(
                new LabelledExample("user-42", dec5, false),
                new LabelledExample("user-42", dec20, true),
                new LabelledExample("user-99", dec5, true)));
        System.out.println("Training set " + training.viewId() + ": " + training.size()
                + " rows, " + training.fullyObservedRows() + " fully observed, "
                + "txn_count_7d defaulted in " + training.defaultedCounts().get("txn_count_7d"));
        System.out.print(TrainingSetExport.toCsv(training));

        // Derived features: avg_txn_value = spend_7d / txn_count_7d,
        // is_high_value chains off it. On Dec 5 both inputs are fresh;
        // by Dec 20 they are stale, so the derived values default —
        // named as defaulted, never computed from substitutes.
        for (Instant when : List.of(dec5, dec20)) {
            FeatureVector derived = store.vector("user-42",
                    List.of("avg_txn_value", "is_high_value"), when);
            System.out.println("Derived vector on " + when.toString().substring(0, 10) + ":");
            derived.values().forEach((name, value) -> System.out.println(
                    "  " + name + " = " + value
                            + (derived.wasDefaulted(name) ? "  (default)" : "")));
        }

        // The same store over HTTP: health, a pinned-view vector, and
        // one ingested row served straight back. Loopback, ephemeral
        // port, closed when the demo ends.
        try (FeatureStoreHttpServer http = new FeatureStoreHttpServer(store, 0)) {
            http.start();
            HttpClient client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + http.port();
            System.out.println("HTTP GET /health -> " + get(client, base + "/health"));
            System.out.println("HTTP GET /entities/user-42/views/churn?version=1"
                    + "&at=2026-12-20T00:00:00Z -> " + get(client,
                            base + "/entities/user-42/views/churn?version=1"
                                    + "&at=2026-12-20T00:00:00Z"));
            HttpResponse<String> ingested = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/ingest"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"entity_id\":\"user-43\",\"feature\":\"plan\","
                                            + "\"value\":\"team\",\"event_time\":"
                                            + "\"2026-12-19T00:00:00Z\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            System.out.println("HTTP POST /ingest -> " + ingested.statusCode()
                    + " " + ingested.body());
            System.out.println("HTTP GET /entities/user-43/features?names=plan"
                    + "&at=2026-12-20T00:00:00Z -> " + get(client,
                            base + "/entities/user-43/features?names=plan"
                                    + "&at=2026-12-20T00:00:00Z"));
        } catch (Exception e) {
            // A sandbox that forbids loopback sockets should not fail
            // the whole demo; say so plainly instead.
            System.out.println("HTTP demo skipped (loopback unavailable here): "
                    + e.getMessage());
        }

        // Persistence: snapshot the whole store to JSON lines and
        // restore it. Derived transformations are code, so they are
        // supplied again by name; everything else — definitions,
        // views, full history — comes back from the snapshot, and the
        // restored store serves the identical pinned vector.
        String snapshot = StoreSnapshot.capture(store);
        FeatureStore restored = StoreSnapshot.restore(snapshot, Map.of(
                "avg_txn_value", Transformations.ratio("spend_7d", "txn_count_7d"),
                "is_high_value", Transformations.isAtLeast("avg_txn_value", 50)));
        SnapshotStats stats = StoreSnapshot.stats(restored);
        System.out.println("Snapshot: " + stats.features() + " features, "
                + stats.derived() + " derived, " + stats.views() + " view versions, "
                + stats.values() + " values, " + stats.entities() + " entities");
        System.out.println("Restored churn@v1 vector on 2026-12-20 matches original: "
                + restored.vector("user-42", "churn", 1, dec20).values()
                        .equals(pinned.values()));

        // Freshness monitoring: the same staleness serving defaults
        // silently, named per feature across every known entity —
        // txn/spend (and the derived values built on them) aged out,
        // plan never goes stale. Point-in-time, so the report for a
        // past incident rebuilds exactly.
        FreshnessReport freshness = store.freshness(dec20);
        System.out.println("Freshness report on "
                + dec20.toString().substring(0, 10) + ":");
        System.out.println(freshness.summary());
        System.out.println("Alerts below 90% fresh: "
                + freshness.alerts(0.9).stream()
                        .map(FeatureFreshness::featureName).toList());

        // Distribution and drift: what plan actually looked like in
        // December, and how the second half of the month compares
        // with the first — free plans gave way to pro/team, while
        // txn_count_7d simply stopped arriving, which reads as
        // insufficient data rather than a reassuring "stable".
        Instant dec10 = dec1.plus(Duration.ofDays(9));
        System.out.println("Distribution of plan over December: "
                + store.distribution("plan", dec1, dec20).summary());
        DriftReport drift = store.drift(dec1, dec10, dec10, dec20);
        System.out.println("Drift, Dec 1-10 -> Dec 10-20:");
        System.out.println(drift.summary());
        System.out.println("Drift alerts at PSI >= " + FeatureDrift.MODERATE_PSI + ": "
                + drift.alerts(FeatureDrift.MODERATE_PSI).stream()
                        .map(FeatureDrift::featureName).toList());

        // Lineage / impact analysis: before retiring txn_count_7d,
        // ask what reads it and which pinned views a change would
        // affect — avg_txn_value and is_high_value are built on it,
        // and churn@v2 names it directly, so it is load-bearing
        // three ways even though only one view lists it.
        FeatureLineage txnLineage = store.lineage("txn_count_7d");
        System.out.println("Lineage of txn_count_7d: dependents "
                + txnLineage.transitiveDependents()
                + ", affected views " + txnLineage.affectedViewIds());
        FeatureLineage avgLineage = store.lineage("avg_txn_value");
        System.out.println("Lineage of avg_txn_value: raw inputs "
                + avgLineage.rawInputs() + " at depth " + avgLineage.depth());

        // Deprecation: txn_count_7d is retired in favour of a
        // 28-day window. New data and new view versions naming it
        // are refused with the reason and the replacement, while
        // churn@v2 — published before the retirement — keeps
        // serving its pinned model from the history that remains.
        store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0,
                Duration.ofDays(28), ValueConstraints.atLeast(0)));
        System.out.println("Deprecation: " + store.deprecate(
                "txn_count_7d", "superseded by the 28-day window",
                "txn_count_28d", dec20).summary());
        try {
            store.ingest("user-42", "txn_count_7d", 9, dec20);
        } catch (IllegalArgumentException e) {
            System.out.println("  ingest refused: " + e.getMessage());
        }
        try {
            store.registerView(new FeatureView(
                    "churn", 3, List.of("plan", "is_active", "txn_count_7d")));
        } catch (IllegalArgumentException e) {
            System.out.println("  churn@v3 refused: " + e.getMessage());
        }
        System.out.println("  pinned churn@v2 as of 2026-12-05 still serves txn_count_7d = "
                + store.vector("user-42", "churn", 2, dec5).values().get("txn_count_7d")
                + "; active features now " + store.activeFeatureNames());
        store.deprecatedUsage().forEach(usage ->
                System.out.println("  retirement checklist: " + usage.summary()));

        // Batch scoring: the nightly job scores the whole cohort
        // against the pinned churn@v2 at one instant — same assembly
        // path as single serving, rows in cohort order, and the
        // coverage summary up front. The ghost entity scores as a
        // fully defaulted row, named as such, instead of vanishing
        // or failing the run.
        BatchScoreResult cohort = store.batchScore(
                List.of("user-42", "user-43", "ghost"), "churn", 2, dec5);
        System.out.println("Batch score: " + cohort.summary());
        cohort.rows().forEach(row -> System.out.println(
                "  " + row.entityId() + " " + row.features().values()
                        + (row.fullyObserved() ? ""
                                : " defaulted " + row.features().defaulted())));

        // Serving explanation: "defaulted" alone cannot tell a
        // stopped pipeline from a never-covered entity, so the same
        // vector can be explained entry by entry — status, the event
        // and TTL behind it, and for the derived avg_txn_value the
        // input explanations nested, naming the culprits. On Dec 20
        // both inputs are stale (and txn_count_7d is the retired
        // feature, flagged, still serving its history).
        VectorExplanation explained = store.explain("user-42",
                List.of("plan", "avg_txn_value"), dec20);
        System.out.println("Explanation: " + explained.summary());
        explained.entry("avg_txn_value").orElseThrow().inputs().forEach(input ->
                System.out.println("    input " + input.summary()
                        + (input.deprecated() ? " [deprecated]" : "")));

        // Expiry forecast: freshness says where serving already
        // defaults; the forecast says where it is about to. Judged
        // at Dec 6 over the next week, user-42's txn/spend values
        // (recorded Dec 3, 7-day TTL) and the derived values built
        // on them stop being fresh on Dec 10 if nothing new lands —
        // named now, while the pipeline can still be fixed, with
        // the limiting raw input to refresh first. plan and
        // is_active have no TTL and never expire.
        ExpiryForecast forecast = store.expiryForecast(dec5, Duration.ofDays(7));
        System.out.println("Expiry forecast over the next 7 days:");
        System.out.println(forecast.summary());
        forecast.soonestEntries().forEach(entry ->
                System.out.println("  expiring: " + entry.summary()));
        System.out.println("  alerts below 90% projected fresh: "
                + forecast.alerts(0.9).stream()
                        .map(FeatureExpiry::featureName).toList());

        // Availability: freshness samples one instant and the expiry
        // forecast looks ahead from one; availability integrates the
        // same judgement over a whole window. Over Dec 1–15 the
        // Dec 3 txn/spend values are fresh for a week and stale
        // after, so the report measures the outage a Dec 5 freshness
        // snapshot (all fresh) and a Dec 20 one (all stale) both
        // miss — with the gaps counted per feature.
        AvailabilityReport availability =
                store.availability(dec1, dec1.plus(Duration.ofDays(14)));
        System.out.println("Availability Dec 1-15:");
        System.out.println(availability.summary());
        System.out.println("  alerts below 90% availability: "
                + availability.alerts(0.9).stream()
                        .map(FeatureAvailability::featureName).toList());

        // Timeline: spend_7d refreshes on Dec 16, and one entity's
        // whole observed history for a feature reads back oldest
        // first — each value's serving span, the stale gap between
        // ageing out on Dec 10 and the Dec 16 refresh, and no entry
        // at all for the defaulted stretch in between. The derived
        // avg_txn_value has no stored history; its timeline is
        // reconstructed from its inputs' change points, so the
        // Dec 16 spend refresh ends its Dec 3 entry without
        // creating a new one (txn_count_7d is still stale — and
        // retired, so it cannot be refreshed at all).
        store.ingest("user-42", "spend_7d", 300, dec1.plus(Duration.ofDays(15)));
        System.out.println(store.timeline("user-42", "spend_7d").summary());
        System.out.println(store.timeline("user-42", "avg_txn_value").summary());
        System.out.println("  serving at Dec 13 (inside the stale gap): "
                + store.timeline("user-42", "avg_txn_value")
                        .servingAt(dec1.plus(Duration.ofDays(12)))
                        .map(entry -> String.valueOf(entry.value()))
                        .orElse("(default)"));

        // Vector diff: what changed in user-42's pinned churn@v2
        // inputs between Dec 6 and Dec 21 — the prediction-moved
        // question. plan really upgraded, is_active never moved,
        // and txn_count_7d quietly became a substitute when it
        // aged out; the derived avg_txn_value defaulted with it,
        // even though spend_7d refreshed on Dec 16. Becoming a
        // substitute is its own kind, not a value change.
        VectorDiff vectorDiff = store.diff("user-42", "churn", 2, dec5, dec20);
        System.out.println(vectorDiff.summary());
        System.out.println("  " + store.diff("user-42",
                List.of("avg_txn_value"), dec5, dec20).changes().get(0).summary());

        // Data lifecycle: retention compaction drops history older
        // than Dec 12 but keeps the value each feature held then
        // (user-42's free plan drops behind the pro anchor), so reads
        // at/after Dec 12 are unchanged; then user-43 asks to be
        // forgotten and every trace goes — serving them afterwards
        // defaults visibly, and repeating the erasure is a no-op
        // that reports existed=false instead of failing.
        CompactionResult compaction = store.compact(dec1.plus(Duration.ofDays(11)));
        System.out.println("Retention compaction: " + compaction.summary());
        System.out.println("user-42 plan as of Dec 20 after compaction: "
                + store.asOf("user-42", "plan", dec20).map(FeatureValue::value)
                        .orElse("(default)"));
        System.out.println("Erasure: " + store.eraseEntity("user-43").summary());
        System.out.println("Entities now: " + store.entityIds()
                + "; erasing user-43 again: "
                + store.eraseEntity("user-43").summary());

        // Audit history: every successful mutation above is in the
        // log, oldest first — and the refused ingest and churn@v3
        // are not, because they changed nothing. No event carries
        // an entity id or a value, so the erasures above prove
        // themselves without remembering who was erased.
        System.out.println("Audit log: " + store.auditLog().size()
                + " events, last sequence " + store.lastAuditSequence()
                + "; the newest five:");
        store.auditSince(store.lastAuditSequence() - 5).forEach(event ->
                System.out.println("  " + event.summary()));
        System.out.println("  deprecations recorded: "
                + store.auditLog(AuditAction.FEATURE_DEPRECATED).size()
                + "; events naming txn_count_7d: "
                + store.auditLogFor("txn_count_7d").size());

        // Correlation: are two features carrying the same signal?
        // A small cohort where spend is exactly ten times the txn
        // count — the pair correlates at 1.0 and one of them is
        // redundant — while session_minutes wanders independently
        // and plan, being categorical, is named as skipped rather
        // than silently dropped. Only entities fresh on both sides
        // pair up; defaults never enter the coefficient.
        FeatureStore cohortStore = new FeatureStore();
        cohortStore.register(new FeatureDef("txn_count_7d",
                FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        cohortStore.register(new FeatureDef("spend_7d",
                FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        cohortStore.register(new FeatureDef("session_minutes",
                FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        cohortStore.register(new FeatureDef("plan",
                FeatureType.CATEGORICAL, "free"));
        double[][] cohortRows = {
                {1, 10, 30}, {2, 20, 5}, {3, 30, 25}, {4, 40, 10}, {5, 50, 20}};
        for (int i = 0; i < cohortRows.length; i++) {
            String entity = "cohort-" + (i + 1);
            cohortStore.ingest(entity, "txn_count_7d", cohortRows[i][0], dec5);
            cohortStore.ingest(entity, "spend_7d", cohortRows[i][1], dec5);
            cohortStore.ingest(entity, "session_minutes", cohortRows[i][2], dec5);
            cohortStore.ingest(entity, "plan", "pro", dec5);
        }
        CorrelationReport correlation = cohortStore.correlations(dec5);
        System.out.println(correlation.summary());
        System.out.println("  redundant at |pearson| >= 0.9: "
                + correlation.redundantPairs(0.9).stream()
                        .map(pair -> pair.featureA() + " ~ " + pair.featureB())
                        .toList());

        // Cohort search: which entities are actually in the
        // high-spend pro segment right now? Only fresh observed
        // values match — cohort-6 is known by plan alone, so its
        // spend is the default 0 and it is excluded and counted,
        // never matched as a zero spender. The limit caps the
        // listed matches while totalMatches counts everyone.
        cohortStore.ingest("cohort-6", "plan", "pro", dec5);
        CohortSearchResult highSpendPro = cohortStore.cohortSearch(List.of(
                CohortPredicate.gte("spend_7d", 30),
                CohortPredicate.eq("plan", "pro")), dec5, 2);
        System.out.println(highSpendPro.summary());

        // Concurrency: the store is thread-safe — serving reads run
        // in parallel, mutations are exclusive, every operation is
        // atomic. Four writers ingest 250 entities each while four
        // readers serve vectors; nothing is lost and the audit
        // sequence stays gapless however the appends interleave.
        FeatureStore concurrent = new FeatureStore();
        concurrent.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        concurrent.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        concurrent.ingest("user-42", "plan", "pro", dec1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        for (int w = 0; w < 4; w++) {
            int writer = w;
            pool.submit(() -> {
                start.await();
                for (int i = 0; i < 250; i++) {
                    concurrent.ingest("writer-" + writer + "-" + i,
                            "txn_count_7d", i, dec1);
                }
                return null;
            });
            pool.submit(() -> {
                start.await();
                for (int i = 0; i < 250; i++) {
                    concurrent.vector("user-42", List.of("plan", "txn_count_7d"), dec1);
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        try {
            if (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("concurrent demo did not finish");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("concurrent demo interrupted", e);
        }
        List<AuditEvent> log = concurrent.auditLog();
        boolean gapless = true;
        for (int i = 0; i < log.size(); i++) {
            gapless &= log.get(i).sequence() == i + 1L;
        }
        System.out.println("Concurrency: 4 writers x 250 ingests + 4 readers x 250"
                + " vectors -> " + concurrent.entityIds().size() + " entities, "
                + log.size() + " audit events, gapless=" + gapless);
    }

    private static String get(HttpClient client, String url) throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        return response.statusCode() + " " + response.body();
    }
}