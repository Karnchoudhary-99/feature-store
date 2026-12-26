package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

/** Expiry routes over the seeded HTTP fixture. */
class HttpExpiryTest {

    private static final String AT = "at=2026-12-07T00:00:00Z";

    @Test
    void forecastsWholeStoreIncludingDerivedLimitingInput() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response =
                    http.get("/expiry?within_days=5&" + AT);
            assertEquals(200, response.status(), response.json());
            // txn_count_7d, spend_7d and the avg_txn_value built on
            // them all expire Dec 10; plan is still in the future at
            // Dec 7 and is_active never expires.
            assertTrue(response.json().contains("\"total_expiring\":3"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"earliest_expiry\":\"2026-12-10T00:00:00Z\""),
                    response.json());
            assertTrue(response.json().contains(
                    "\"name\":\"avg_txn_value\",\"derived\":true"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"limiting_feature\":\"spend_7d\""), response.json());
            assertTrue(response.json().contains("\"view\":null"),
                    response.json());
        }
    }

    @Test
    void scopesToPinnedAndLatestViewVersions() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response pinned = http.get(
                    "/expiry?within_days=5&view=churn&version=1&" + AT);
            assertEquals(200, pinned.status(), pinned.json());
            assertTrue(pinned.json().contains("\"view\":\"churn@v1\""),
                    pinned.json());
            assertTrue(pinned.json().contains("\"total_expiring\":0"),
                    pinned.json());

            FeatureStoreHttpServer.Response latest = http.get(
                    "/expiry?within_hours=120&view=churn&" + AT);
            assertEquals(200, latest.status(), latest.json());
            assertTrue(latest.json().contains("\"view\":\"churn@v2\""),
                    latest.json());
            assertTrue(latest.json().contains("\"total_expiring\":1"),
                    latest.json());
            assertTrue(latest.json().contains("\"horizon_seconds\":432000"),
                    latest.json());
        }
    }

    @Test
    void singleFeatureCarriesForecastContext() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/expiry/avg_txn_value?within_minutes=7200&" + AT);
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains(
                    "\"feature\":{\"name\":\"avg_txn_value\""), response.json());
            assertTrue(response.json().contains("\"expiring\":1"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"remaining_seconds\":259200"), response.json());
        }
    }

    @Test
    void horizonIsRequiredExactlyOnceAndPositive() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response missing = http.get("/expiry?" + AT);
            assertEquals(400, missing.status(), missing.json());
            assertTrue(missing.json().contains("within_days"), missing.json());

            FeatureStoreHttpServer.Response twice = http.get(
                    "/expiry?within_days=5&within_hours=5&" + AT);
            assertEquals(400, twice.status(), twice.json());
            assertTrue(twice.json().contains("exactly one"), twice.json());

            FeatureStoreHttpServer.Response zero =
                    http.get("/expiry?within_days=0&" + AT);
            assertEquals(400, zero.status(), zero.json());
            assertTrue(zero.json().contains("must be positive"), zero.json());

            FeatureStoreHttpServer.Response word =
                    http.get("/expiry?within_days=soon&" + AT);
            assertEquals(400, word.status(), word.json());
        }
    }

    @Test
    void unknownFeatureAndViewAre404() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(404, http.get("/expiry/nope?within_days=5&" + AT)
                    .status());
            assertEquals(404, http.get(
                    "/expiry?within_days=5&view=nope&" + AT).status());
            assertEquals(404, http.get(
                    "/expiry?within_days=5&view=churn&version=9&" + AT)
                    .status());
            assertEquals(400, http.get(
                    "/expiry?within_days=5&version=1&" + AT).status());
        }
    }
}
