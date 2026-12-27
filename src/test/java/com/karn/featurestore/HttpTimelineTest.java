package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Timeline route over the seeded HTTP fixture. */
class HttpTimelineTest {

    @Test
    void rawTimelineWithWindowAndLimit() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            http.store.ingest("user-42", "txn_count_7d", 20,
                    HttpTestSupport.DEC1.plus(Duration.ofDays(15)));

            FeatureStoreHttpServer.Response all = http.get(
                    "/entities/user-42/timeline?feature=txn_count_7d");
            assertEquals(200, all.status(), all.json());
            assertTrue(all.json().contains("\"total_matching\":2"), all.json());
            assertTrue(all.json().contains("\"value\":12"), all.json());
            assertTrue(all.json().contains("\"value\":20"), all.json());
            // Dec 3 value aged out Dec 10, refreshed Dec 16.
            assertTrue(all.json().contains(
                    "\"total_stale_gap_seconds\":518400"), all.json());

            FeatureStoreHttpServer.Response limited = http.get(
                    "/entities/user-42/timeline?feature=txn_count_7d&limit=1");
            assertEquals(200, limited.status(), limited.json());
            assertTrue(limited.json().contains("\"truncated\":true"),
                    limited.json());
            assertTrue(limited.json().contains("\"value\":20"), limited.json());

            FeatureStoreHttpServer.Response windowed = http.get(
                    "/entities/user-42/timeline?feature=txn_count_7d"
                            + "&from=2026-12-10T00:00:00Z"
                            + "&to=2026-12-20T00:00:00Z");
            assertEquals(200, windowed.status(), windowed.json());
            assertTrue(windowed.json().contains("\"total_matching\":1"),
                    windowed.json());
        }
    }

    @Test
    void derivedTimelineReconstructedOverHttp() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/user-42/timeline?feature=avg_txn_value");
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"derived\":true"),
                    response.json());
            // spend 120 / txn 12 at Dec 3, fresh through Dec 10.
            assertTrue(response.json().contains("\"value\":10"), response.json());
            assertTrue(response.json().contains(
                    "\"event_time\":\"2026-12-03T00:00:00Z\""), response.json());
            assertTrue(response.json().contains(
                    "\"fresh_through\":\"2026-12-10T00:00:00Z\""),
                    response.json());
        }
    }

    @Test
    void unknownEntityEmptyUnknownFeature404() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response ghost = http.get(
                    "/entities/ghost/timeline?feature=plan");
            assertEquals(200, ghost.status(), ghost.json());
            assertTrue(ghost.json().contains("\"entries\":[]"), ghost.json());

            FeatureStoreHttpServer.Response typo = http.get(
                    "/entities/user-42/timeline?feature=txn_count");
            assertEquals(404, typo.status(), typo.json());
            assertTrue(typo.json().contains("unknown feature"), typo.json());
        }
    }

    @Test
    void missingFeatureAndBadParamsRefused() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(400, http.get("/entities/user-42/timeline").status());
            assertEquals(400, http.get(
                    "/entities/user-42/timeline?feature=plan&limit=0").status());
            assertEquals(400, http.get(
                    "/entities/user-42/timeline?feature=plan&from=soon").status());
            assertEquals(400, http.get(
                    "/entities/user-42/timeline?feature=plan"
                            + "&from=2026-12-10T00:00:00Z"
                            + "&to=2026-12-10T00:00:00Z").status());
        }
    }
}
