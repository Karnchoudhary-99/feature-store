package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

/** Explanation routes over the seeded HTTP fixture. */
class HttpExplainTest {

    @Test
    void explainsAdHocNamesWithNestedDerivedInputs() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/user-42/explain?names=plan,avg_txn_value"
                            + "&at=2026-12-21T00:00:00Z");
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"view\":null"), response.json());
            assertTrue(response.json().contains("\"observed_count\":1"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"feature\":\"plan\",\"status\":\"fresh\",\"value\":\"pro\""),
                    response.json());
            assertTrue(response.json().contains(
                    "\"feature\":\"avg_txn_value\",\"status\":\"stale\""),
                    response.json());
            // The culprit inputs are nested, with their expiry named.
            assertTrue(response.json().contains(
                    "\"inputs\":[{\"feature\":\"spend_7d\",\"status\":\"stale\""),
                    response.json());
            assertTrue(response.json().contains(
                    "\"expires_at\":\"2026-12-10T00:00:00Z\""), response.json());
        }
    }

    @Test
    void explainsPinnedAndLatestViewVersions() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response pinned = http.get(
                    "/entities/user-42/views/churn/explain?version=1"
                            + "&at=2026-12-21T00:00:00Z");
            assertEquals(200, pinned.status(), pinned.json());
            assertTrue(pinned.json().contains("\"view\":\"churn@v1\""),
                    pinned.json());
            assertTrue(pinned.json().contains(
                    "\"feature_names\":[\"plan\",\"is_active\"]"), pinned.json());

            FeatureStoreHttpServer.Response latest = http.get(
                    "/entities/user-42/views/churn/explain"
                            + "?at=2026-12-21T00:00:00Z");
            assertEquals(200, latest.status(), latest.json());
            assertTrue(latest.json().contains("\"view\":\"churn@v2\""),
                    latest.json());
            assertTrue(latest.json().contains("\"defaulted\":[\"txn_count_7d\"]"),
                    latest.json());
        }
    }

    @Test
    void explanationAgreesWithTheServedVector() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            String at = "at=2026-12-21T00:00:00Z";
            FeatureStoreHttpServer.Response served = http.get(
                    "/entities/user-42/views/churn?version=2&" + at);
            FeatureStoreHttpServer.Response explained = http.get(
                    "/entities/user-42/views/churn/explain?version=2&" + at);
            assertEquals(200, served.status(), served.json());
            assertEquals(200, explained.status(), explained.json());
            // Same defaulted names on both surfaces, same instant.
            assertTrue(served.json().contains("\"defaulted\":[\"txn_count_7d\"]"),
                    served.json());
            assertTrue(explained.json().contains(
                    "\"defaulted\":[\"txn_count_7d\"]"), explained.json());
            assertTrue(explained.json().contains("\"at\":\"2026-12-21T00:00:00Z\""),
                    explained.json());
        }
    }

    @Test
    void unknownEntityExplainsAsMissing() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/ghost/explain?names=plan"
                            + "&at=2026-12-21T00:00:00Z");
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"observed_count\":0"),
                    response.json());
            assertTrue(response.json().contains("\"status\":\"missing\""),
                    response.json());
        }
    }

    @Test
    void badRequestsKeepTheOneErrorShape() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(400, http.get("/entities/user-42/explain").status());
            assertEquals(400, http.get(
                    "/entities/user-42/explain?names=plna").status());
            assertEquals(400, http.get(
                    "/entities/user-42/explain?names=plan,plan").status());
            FeatureStoreHttpServer.Response unknownView = http.get(
                    "/entities/user-42/views/nope/explain");
            assertEquals(404, unknownView.status(), unknownView.json());
            assertTrue(unknownView.json().startsWith("{\"error\":"),
                    unknownView.json());
            assertEquals(404, http.get(
                    "/entities/user-42/views/churn/explain?version=9").status());
            assertEquals(404, http.get(
                    "/entities/user-42/views/churn/bogus").status());
            assertEquals(405, http.post(
                    "/entities/user-42/explain?names=plan", "").status());
        }
    }
}
