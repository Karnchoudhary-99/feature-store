package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HttpServingTest {

    @Test
    void servesVectorPointInTimeWithDefaultedMarkers() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            // Dec 5: txn_count_7d fresh, plan upgrade (Dec 11) invisible,
            // so plan defaults — the training-row read, over HTTP.
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/user-42/features?names=txn_count_7d,plan,avg_txn_value"
                            + "&at=2026-12-05T00:00:00Z");
            assertEquals(200, response.status());
            assertEquals("{\"entity_id\":\"user-42\",\"at\":\"2026-12-05T00:00:00Z\","
                    + "\"features\":{\"txn_count_7d\":12,\"plan\":\"free\","
                    + "\"avg_txn_value\":10},\"defaulted\":[\"plan\"]}",
                    response.json());
        }
    }

    @Test
    void staleValuesDefaultVisibly() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/user-42/features?names=txn_count_7d,plan"
                            + "&at=2026-12-20T00:00:00Z");
            assertEquals(200, response.status());
            assertTrue(response.json().contains(
                    "\"features\":{\"txn_count_7d\":0,\"plan\":\"pro\"}"));
            assertTrue(response.json().contains("\"defaulted\":[\"txn_count_7d\"]"));
        }
    }

    @Test
    void pinnedViewServesExactlyThatVersion() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response pinned = http.get(
                    "/entities/user-42/views/churn?version=1&at=2026-12-20T00:00:00Z");
            assertEquals(200, pinned.status());
            assertTrue(pinned.json().contains("\"view\":\"churn@v1\""));
            assertTrue(pinned.json().contains(
                    "\"features\":{\"plan\":\"pro\",\"is_active\":true}"));

            // No version: latest, and the response names what was served.
            FeatureStoreHttpServer.Response latest = http.get(
                    "/entities/user-42/views/churn?at=2026-12-20T00:00:00Z");
            assertTrue(latest.json().contains("\"view\":\"churn@v2\""));

            FeatureStoreHttpServer.Response missing = http.get(
                    "/entities/user-42/views/churn?version=9");
            assertEquals(404, missing.status());
            assertTrue(missing.json().contains("published versions are [1, 2]"));
        }
    }

    @Test
    void unknownEntityDefaultsEverythingRatherThan404() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/user-99/features?names=plan,is_active"
                            + "&at=2026-12-05T00:00:00Z");
            assertEquals(200, response.status());
            assertTrue(response.json().contains(
                    "\"features\":{\"plan\":\"free\",\"is_active\":false}"));
            assertTrue(response.json().contains(
                    "\"defaulted\":[\"plan\",\"is_active\"]"));
        }
    }

    @Test
    void epochSecondsAtAndPercentEncodedEntityId() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            long epoch = HttpTestSupport.DEC1.plusSeconds(4L * 24 * 3600).getEpochSecond();
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/user%2F42/features?names=plan&at=" + epoch);
            // "user/42" is a different (unknown) entity: defaulted, not an error.
            assertEquals(200, response.status());
            assertTrue(response.json().contains("\"entity_id\":\"user/42\""));
            assertTrue(response.json().contains("\"defaulted\":[\"plan\"]"));
        }
    }

    @Test
    void servingValidationErrorsAre400() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(400, http.get("/entities/user-42/features").status());
            assertEquals(400, http.get(
                    "/entities/user-42/features?names=plan,plan").status());
            assertEquals(400, http.get(
                    "/entities/user-42/features?names=plan,,is_active").status());
            assertEquals(400, http.get(
                    "/entities/user-42/features?names=nope").status());
            assertEquals(400, http.get(
                    "/entities/user-42/features?names=plan&at=tomorrow").status());
        }
    }
}
