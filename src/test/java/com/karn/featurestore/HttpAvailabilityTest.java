package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

/** Availability routes over the seeded HTTP fixture. */
class HttpAvailabilityTest {

    private static final String WINDOW =
            "from=2026-12-01T00:00:00Z&to=2026-12-15T00:00:00Z";

    @Test
    void reportsWholeStoreIncludingDerived() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response =
                    http.get("/availability?" + WINDOW);
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"window_seconds\":1209600"),
                    response.json());
            assertTrue(response.json().contains("\"view\":null"),
                    response.json());
            // txn/spend/avg gap twice each (missing, then stale),
            // plan and is_active once each (missing until they land).
            assertTrue(response.json().contains("\"total_gaps\":8"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"name\":\"avg_txn_value\",\"derived\":true"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"entity_id\":\"user-42\""), response.json());
        }
    }

    @Test
    void scopesToPinnedAndLatestViewVersions() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response pinned = http.get(
                    "/availability?view=churn&version=1&" + WINDOW);
            assertEquals(200, pinned.status(), pinned.json());
            assertTrue(pinned.json().contains("\"view\":\"churn@v1\""),
                    pinned.json());
            assertTrue(pinned.json().contains("\"total_gaps\":2"),
                    pinned.json());

            FeatureStoreHttpServer.Response latest = http.get(
                    "/availability?view=churn&" + WINDOW);
            assertEquals(200, latest.status(), latest.json());
            assertTrue(latest.json().contains("\"view\":\"churn@v2\""),
                    latest.json());
            assertTrue(latest.json().contains("\"total_gaps\":4"),
                    latest.json());
        }
    }

    @Test
    void singleFeatureCarriesWindowContext() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/availability/avg_txn_value?" + WINDOW);
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains(
                    "\"feature\":{\"name\":\"avg_txn_value\""), response.json());
            // Missing Dec 1–3, fresh Dec 3–10, stale Dec 10–15.
            assertTrue(response.json().contains("\"availability_rate\":0.5"),
                    response.json());
            assertTrue(response.json().contains("\"missing_seconds\":172800"),
                    response.json());
            assertTrue(response.json().contains("\"stale_seconds\":432000"),
                    response.json());
        }
    }

    @Test
    void windowIsRequiredAndMustRunForwards() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response missing =
                    http.get("/availability?to=2026-12-15T00:00:00Z");
            assertEquals(400, missing.status(), missing.json());
            assertTrue(missing.json().contains("'from' is required"),
                    missing.json());

            FeatureStoreHttpServer.Response backwards = http.get(
                    "/availability?from=2026-12-15T00:00:00Z"
                            + "&to=2026-12-01T00:00:00Z");
            assertEquals(400, backwards.status(), backwards.json());

            FeatureStoreHttpServer.Response unknown =
                    http.get("/availability/nope?" + WINDOW);
            assertEquals(404, unknown.status(), unknown.json());

            FeatureStoreHttpServer.Response unknownView = http.get(
                    "/availability?view=nope&" + WINDOW);
            assertEquals(404, unknownView.status(), unknownView.json());
        }
    }
}
