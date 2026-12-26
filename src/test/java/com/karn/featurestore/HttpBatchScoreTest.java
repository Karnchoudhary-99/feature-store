package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class HttpBatchScoreTest {

    @Test
    void scoresBodyEntitiesAgainstPinnedViewWithCoverageFirst()
            throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.post(
                    "/batch-score?view=churn&version=2"
                            + "&at=2026-12-04T00:00:00Z",
                    "# nightly cohort\nuser-42\nghost\n");
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"view\":\"churn@v2\""),
                    response.json());
            assertTrue(response.json().contains("\"entities\":2"),
                    response.json());
            // user-42's plan lands Dec 11 (future at Dec 4) and the
            // ghost has nothing: nobody is fully observed.
            assertTrue(response.json().contains(
                    "\"fully_observed_rows\":0"), response.json());
            assertTrue(response.json().contains(
                    "\"defaulted_counts\":{\"plan\":2,\"is_active\":1,"
                            + "\"txn_count_7d\":1}"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"entity_id\":\"user-42\",\"features\":{\"plan\":\"free\","
                            + "\"is_active\":true,\"txn_count_7d\":12},"
                            + "\"defaulted\":[\"plan\"]"),
                    response.json());
        }
    }

    @Test
    void adHocNamesScoreWithoutAView() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.post(
                    "/batch-score?names=txn_count_7d,is_active"
                            + "&at=2026-12-04T00:00:00Z",
                    "user-42\n");
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"view\":null"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"fully_observed_rows\":1"), response.json());
            assertTrue(response.json().contains(
                    "\"fully_observed_rate\":1"), response.json());
        }
    }

    @Test
    void refusesAmbiguousUnknownAndMalformedRequests() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(400, http.post("/batch-score", "user-42\n").status());
            assertEquals(400, http.post(
                    "/batch-score?view=churn&names=plan",
                    "user-42\n").status());
            assertEquals(400, http.post(
                    "/batch-score?names=plan&version=1",
                    "user-42\n").status());
            assertEquals(404, http.post(
                    "/batch-score?view=churn&version=99",
                    "user-42\n").status());
            assertEquals(404, http.post(
                    "/batch-score?view=nope", "user-42\n").status());
            assertEquals(400, http.post(
                    "/batch-score?names=nope", "user-42\n").status());
            assertEquals(400, http.post(
                    "/batch-score?view=churn", "").status());
            FeatureStoreHttpServer.Response dupe = http.post(
                    "/batch-score?view=churn", "user-42\nuser-42\n");
            assertEquals(400, dupe.status());
            assertTrue(dupe.json().contains("line 2"), dupe.json());
            assertEquals(405, http.get("/batch-score?view=churn").status());
        }
    }
}
