package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class HttpDistributionDriftTest {

    private static final String WINDOW = "from=2026-12-01T00:00:00Z&to=2026-12-20T00:00:00Z";
    private static final String DRIFT_WINDOWS =
            "baseline_from=2026-12-01T00:00:00Z&baseline_to=2026-12-10T00:00:00Z"
                    + "&current_from=2026-12-10T00:00:00Z&current_to=2026-12-20T00:00:00Z";

    @Test
    void singleFeatureDistribution() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response numeric =
                    http.get("/distribution/txn_count_7d?" + WINDOW);
            assertEquals(200, numeric.status());
            assertTrue(numeric.json().contains(
                    "\"feature\":\"txn_count_7d\",\"type\":\"NUMERIC\",\"derived\":false"));
            assertTrue(numeric.json().contains("\"observations\":1,\"entities\":1"));
            assertTrue(numeric.json().contains("\"mean\":12"));
            assertTrue(numeric.json().contains("\"categories\":{}"));

            FeatureStoreHttpServer.Response categorical =
                    http.get("/distribution/plan?" + WINDOW);
            assertEquals(200, categorical.status());
            assertTrue(categorical.json().contains("\"numeric\":null"));
            assertTrue(categorical.json().contains(
                    "\"categories\":{\"pro\":{\"count\":1,\"share\":1}}"));
        }
    }

    @Test
    void distributionReportScopedToPinnedView() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response pinned =
                    http.get("/distribution?view=churn&version=1&" + WINDOW);
            assertEquals(200, pinned.status());
            assertTrue(pinned.json().contains("\"view\":\"churn@v1\""));
            assertTrue(pinned.json().contains("\"feature\":\"plan\""));
            assertTrue(!pinned.json().contains("txn_count_7d"),
                    "churn@v1 is plan + is_active only");

            FeatureStoreHttpServer.Response latest =
                    http.get("/distribution?view=churn&" + WINDOW);
            assertTrue(latest.json().contains("\"view\":\"churn@v2\""),
                    "unpinned serves latest and names it");
        }
    }

    @Test
    void driftNamesShiftedAndUnjudgeableFeatures() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            for (int i = 1; i <= 5; i++) {
                http.store.ingest("base-" + i, "txn_count_7d", i,
                        HttpTestSupport.DEC1.plus(Duration.ofDays(1)));
                http.store.ingest("cur-" + i, "txn_count_7d", i + 100,
                        HttpTestSupport.DEC1.plus(Duration.ofDays(11)));
            }
            FeatureStoreHttpServer.Response single =
                    http.get("/drift/txn_count_7d?" + DRIFT_WINDOWS);
            assertEquals(200, single.status());
            assertTrue(single.json().contains("\"status\":\"SIGNIFICANT\""));
            assertTrue(single.json().contains("\"ks_statistic\":1"));
            // Baseline mean (12 + 1..5) / 6 = 4.5, current mean 103.
            assertTrue(single.json().contains("\"mean_shift\":98.5"));

            FeatureStoreHttpServer.Response report = http.get("/drift?" + DRIFT_WINDOWS);
            assertEquals(200, report.status());
            assertTrue(report.json().contains("\"drifted\":[\"txn_count_7d\"]"));
            assertTrue(report.json().contains("\"insufficient_data\":["),
                    "features with an empty window are named, not read as stable");
            assertTrue(report.json().contains("\"status\":\"INSUFFICIENT_DATA\""));
            assertTrue(report.json().contains("\"psi\":null"));
        }
    }

    @Test
    void distributionAndDriftErrorsKeepTheJsonShape() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(400, http.get("/distribution/plan").status(),
                    "window bounds are required, never guessed");
            assertEquals(400, http.get("/distribution/plan?from=soon&to="
                    + "2026-12-20T00:00:00Z").status());
            assertEquals(400, http.get("/distribution/plan?from=2026-12-20T00:00:00Z"
                    + "&to=2026-12-01T00:00:00Z").status());
            assertEquals(404, http.get("/distribution/nope?" + WINDOW).status());
            assertEquals(404, http.get("/distribution?view=nope&" + WINDOW).status());
            assertEquals(400, http.get("/distribution?version=1&" + WINDOW).status());
            assertEquals(405, http.post("/distribution?" + WINDOW, "").status());
            assertEquals(404, http.get("/distribution/plan/extra?" + WINDOW).status());

            assertEquals(400, http.get("/drift/plan").status());
            assertEquals(404, http.get("/drift/nope?" + DRIFT_WINDOWS).status());
            assertEquals(405, http.post("/drift?" + DRIFT_WINDOWS, "").status());
            FeatureStoreHttpServer.Response error = http.get("/drift/plan");
            assertTrue(error.json().startsWith("{\"error\":"));
        }
    }
}
