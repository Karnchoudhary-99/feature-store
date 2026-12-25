package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HttpDiscoveryTest {

    @Test
    void healthReportsRegistrySizes() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get("/health");
            assertEquals(200, response.status());
            assertEquals("{\"status\":\"ok\",\"features\":5,\"derived_features\":1,"
                    + "\"views\":1,\"entities\":1}", response.json());
        }
    }

    @Test
    void listsFeatureDefinitionsWithDerivedInputs() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response all = http.get("/features");
            assertEquals(200, all.status());
            assertTrue(all.json().contains("\"name\":\"plan\",\"type\":\"CATEGORICAL\","
                    + "\"default\":\"free\",\"ttl_seconds\":null,\"derived\":false"));
            assertTrue(all.json().contains("\"ttl_seconds\":604800"));

            FeatureStoreHttpServer.Response derived = http.get("/features/avg_txn_value");
            assertEquals(200, derived.status());
            assertTrue(derived.json().contains("\"derived\":true,\"constraints\":null,"
                    + "\"inputs\":[\"spend_7d\",\"txn_count_7d\"]"));
        }
    }

    @Test
    void unknownFeatureIs404WithJsonError() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get("/features/nope");
            assertEquals(404, response.status());
            assertEquals("{\"error\":\"unknown feature 'nope'\"}", response.json());
        }
    }

    @Test
    void viewsLatestAndPinned() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response all = http.get("/views");
            assertEquals(200, all.status());
            assertTrue(all.json().contains("\"id\":\"churn@v1\""));
            assertTrue(all.json().contains("\"id\":\"churn@v2\""));

            FeatureStoreHttpServer.Response latest = http.get("/views/churn");
            assertTrue(latest.json().contains("\"id\":\"churn@v2\""));

            FeatureStoreHttpServer.Response pinned = http.get("/views/churn/v1");
            assertEquals(200, pinned.status());
            assertTrue(pinned.json().contains(
                    "\"features\":[\"plan\",\"is_active\"]"));

            FeatureStoreHttpServer.Response missing = http.get("/views/churn/9");
            assertEquals(404, missing.status());
            assertTrue(missing.json().contains("published versions are [1, 2]"));

            FeatureStoreHttpServer.Response badVersion = http.get("/views/churn/latest");
            assertEquals(400, badVersion.status());
        }
    }

    @Test
    void unknownRouteAndWrongMethod() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(404, http.get("/nope").status());
            assertEquals(405, http.post("/health", "").status());
            assertEquals(405, http.get("/ingest").status());
        }
    }
}
