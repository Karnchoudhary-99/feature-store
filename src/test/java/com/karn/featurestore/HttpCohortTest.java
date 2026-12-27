package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Cohort route over the seeded HTTP fixture. */
class HttpCohortTest {

    private static final String AT = "2026-12-04T00:00:00Z";

    private static void seed(HttpTestSupport http) {
        // u1/u2 fresh spenders at Dec 4 beside user-42 (spend 120);
        // u3 is known by plan only, so its spend is defaulted and
        // it must be excluded, never matched on the default.
        http.store.ingest("u1", "spend_7d", 50,
                HttpTestSupport.DEC1.plus(Duration.ofDays(2)));
        http.store.ingest("u2", "spend_7d", 10,
                HttpTestSupport.DEC1.plus(Duration.ofDays(2)));
        http.store.ingest("u3", "plan", "pro",
                HttpTestSupport.DEC1.plus(Duration.ofDays(2)));
    }

    @Test
    void whereClauseFindsCohortAndCountsExcluded() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            seed(http);
            FeatureStoreHttpServer.Response response = http.get(
                    "/cohort?where=spend_7d:gte:30&at=" + AT);

            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains(
                    "\"entity_ids\":[\"u1\",\"user-42\"]"), response.json());
            assertTrue(response.json().contains("\"excluded_entities\":1"),
                    response.json());
            assertTrue(response.json().contains("\"total_matches\":2"),
                    response.json());
        }
    }

    @Test
    void derivedClauseJudgesThroughInputs() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            seed(http);
            // user-42: avg_txn_value 120/12 = 10. u1/u2 have no
            // txn_count_7d, so the derived feature defaults for
            // them and they are excluded.
            FeatureStoreHttpServer.Response response = http.get(
                    "/cohort?where=avg_txn_value:gte:5&at=" + AT);

            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains(
                    "\"entity_ids\":[\"user-42\"]"), response.json());
        }
    }

    @Test
    void limitCapsListButCountsEveryone() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            seed(http);
            FeatureStoreHttpServer.Response response = http.get(
                    "/cohort?where=spend_7d:gte:30&limit=1&at=" + AT);

            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"entity_ids\":[\"u1\"]"),
                    response.json());
            assertTrue(response.json().contains("\"total_matches\":2"),
                    response.json());
            assertTrue(response.json().contains("\"truncated\":true"),
                    response.json());
        }
    }

    @Test
    void missingOrBadWhereIs400() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            seed(http);
            assertEquals(400, http.get("/cohort?at=" + AT).status());
            assertEquals(400,
                    http.get("/cohort?where=nope:eq:1&at=" + AT).status());
            assertEquals(400, http.get(
                    "/cohort?where=plan:gt:free&at=" + AT).status());
            assertEquals(400, http.get(
                    "/cohort?where=spend_7d:gte:30&limit=0&at=" + AT)
                    .status());
        }
    }
}
