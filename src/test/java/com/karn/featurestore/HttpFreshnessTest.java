package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HttpFreshnessTest {

    @Test
    void reportAtAnInstantNamesStaleFeatures() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response =
                    http.get("/freshness?at=2026-12-20T00:00:00Z");
            assertEquals(200, response.status());
            assertTrue(response.json().contains(
                    "\"at\":\"2026-12-20T00:00:00Z\",\"entities\":1,"
                            + "\"mean_fresh_rate\":0.4,\"fully_fresh\":false"));
            assertTrue(response.json().contains(
                    "\"feature\":\"txn_count_7d\",\"derived\":false,\"status\":\"STALE\""));
            assertTrue(response.json().contains(
                    "\"feature\":\"avg_txn_value\",\"derived\":true,\"status\":\"STALE\""));
            assertTrue(response.json().contains(
                    "\"feature\":\"plan\",\"derived\":false,\"status\":\"FRESH\""));
            assertTrue(response.json().contains("\"stale_entities\":[\"user-42\"]"));
        }
    }

    @Test
    void singleFeatureReport() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response =
                    http.get("/freshness/txn_count_7d?at=2026-12-05T00:00:00Z");
            assertEquals(200, response.status());
            assertTrue(response.json().contains(
                    "\"at\":\"2026-12-05T00:00:00Z\",\"feature\":\"txn_count_7d\""));
            assertTrue(response.json().contains("\"status\":\"FRESH\",\"ttl_seconds\":604800"));
            assertTrue(response.json().contains("\"fresh_rate\":1"));
            assertTrue(response.json().contains(
                    "\"newest_event_time\":\"2026-12-03T00:00:00Z\""));
            assertTrue(response.json().contains("\"max_age_seconds\":172800"));
        }
    }

    @Test
    void viewScopedReportPinnedAndLatest() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response pinned =
                    http.get("/freshness?view=churn&version=1&at=2026-12-20T00:00:00Z");
            assertEquals(200, pinned.status());
            assertTrue(pinned.json().contains("\"view\":\"churn@v1\""));
            assertTrue(pinned.json().contains("\"fully_fresh\":true"),
                    "churn@v1 is plan + is_active, neither goes stale");
            assertTrue(!pinned.json().contains("txn_count_7d"));

            FeatureStoreHttpServer.Response latest =
                    http.get("/freshness?view=churn&at=2026-12-20T00:00:00Z");
            assertEquals(200, latest.status());
            assertTrue(latest.json().contains("\"view\":\"churn@v2\""),
                    "unpinned serves latest and names it");
            assertTrue(latest.json().contains("\"fully_fresh\":false"));
        }
    }

    @Test
    void freshnessErrorsKeepTheJsonShape() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(404, http.get("/freshness/nope").status());
            assertEquals(404, http.get("/freshness?view=nope").status());
            FeatureStoreHttpServer.Response badVersion =
                    http.get("/freshness?view=churn&version=9");
            assertEquals(404, badVersion.status());
            assertTrue(badVersion.json().contains("published versions are [1, 2]"));
            assertEquals(400, http.get("/freshness?version=1").status());
            assertEquals(400, http.get("/freshness?at=soon").status());
            assertEquals(405, http.post("/freshness", "").status());
            assertEquals(404, http.get("/freshness/plan/extra").status());
        }
    }
}
