package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Deprecation over HTTP is discovery-only, like erasure: the
 * feature list says plainly that a feature is retired, why, and
 * what to use instead, and ingestion is refused with the usual
 * error shape — but there is no unauthenticated route that retires
 * a feature. That decision goes through the library or the CLI.
 */
class HttpDeprecationTest {

    private static final Instant DEC20 = Instant.parse("2026-12-20T00:00:00Z");

    private HttpTestSupport http() throws Exception {
        HttpTestSupport http = new HttpTestSupport();
        http.store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
        http.store.deprecate("txn_count_7d", "superseded by the 28-day window",
                "txn_count_28d", DEC20);
        return http;
    }

    @Test
    void discoveryShowsDeprecationReasonAndReplacement() throws Exception {
        try (HttpTestSupport http = http()) {
            FeatureStoreHttpServer.Response retired = http.get("/features/txn_count_7d");
            assertEquals(200, retired.status());
            assertTrue(retired.json().contains("\"deprecated\":true"), retired.json());
            assertTrue(retired.json().contains(
                    "\"reason\":\"superseded by the 28-day window\""), retired.json());
            assertTrue(retired.json().contains("\"replacement\":\"txn_count_28d\""),
                    retired.json());
            assertTrue(retired.json().contains("\"deprecated_at\":\"2026-12-20T00:00:00Z\""),
                    retired.json());

            FeatureStoreHttpServer.Response active = http.get("/features/plan");
            assertTrue(active.json().contains("\"deprecated\":false"), active.json());
            assertTrue(active.json().contains("\"deprecation\":null"), active.json());

            FeatureStoreHttpServer.Response list = http.get("/features");
            assertTrue(list.json().contains("\"deprecated\":true"), list.json());
        }
    }

    @Test
    void ingestOfDeprecatedFeatureIs400AndBatchReportsTheRow() throws Exception {
        try (HttpTestSupport http = http()) {
            FeatureStoreHttpServer.Response bad = http.post("/ingest",
                    "{\"entity_id\":\"user-42\",\"feature\":\"txn_count_7d\",\"value\":9,"
                            + "\"event_time\":\"2026-12-20T00:00:00Z\"}");
            assertEquals(400, bad.status());
            assertTrue(bad.json().contains("is deprecated"), bad.json());
            assertTrue(bad.json().contains("txn_count_28d"), bad.json());

            FeatureStoreHttpServer.Response batch = http.post(
                    "/ingest/batch?format=jsonl",
                    "{\"entity_id\":\"user-42\",\"feature\":\"txn_count_7d\",\"value\":9,"
                            + "\"event_time\":\"2026-12-20T00:00:00Z\"}\n"
                            + "{\"entity_id\":\"user-42\",\"feature\":\"plan\","
                            + "\"value\":\"team\",\"event_time\":\"2026-12-20T00:00:00Z\"}\n");
            assertEquals(200, batch.status());
            assertTrue(batch.json().contains("\"ingested\":1"), batch.json());
            assertTrue(batch.json().contains("is deprecated"), batch.json());
        }
    }

    @Test
    void deprecatedRouteIsTheRetirementChecklist() throws Exception {
        try (HttpTestSupport http = http()) {
            // churn@v2 names txn_count_7d; avg_txn_value reads it too.
            FeatureStoreHttpServer.Response checklist = http.get("/deprecated");
            assertEquals(200, checklist.status());
            assertTrue(checklist.json().contains("\"still_in_use\":true"),
                    checklist.json());
            assertTrue(checklist.json().contains("\"id\":\"churn@v2\""),
                    checklist.json());
            assertTrue(checklist.json().contains("\"replacement\":\"txn_count_28d\""),
                    checklist.json());
        }
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response empty = http.get("/deprecated");
            assertEquals(200, empty.status());
            assertEquals("{\"deprecated\":[]}", empty.json());
        }
    }

    @Test
    void pinnedViewStillServesTheDeprecatedFeature() throws Exception {
        try (HttpTestSupport http = http()) {
            // churn@v2 names txn_count_7d; user-42's value is 12 from
            // Dec 3, inside its 7-day TTL on Dec 5.
            Instant dec5 = HttpTestSupport.DEC1.plus(Duration.ofDays(4));
            FeatureStoreHttpServer.Response served = http.get(
                    "/entities/user-42/views/churn?version=2&at=" + dec5);
            assertEquals(200, served.status());
            assertTrue(served.json().contains("\"txn_count_7d\":12"), served.json());
        }
    }
}
