package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The audit log over HTTP: read-only, same filters and JSON shape
 * as the CLI, and mutations made through the API itself show up in
 * it — an ingest POST is history like any other.
 */
class HttpAuditTest {

    @Test
    void theWholeLogIsServedOldestFirst() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get("/audit");
            assertEquals(200, response.status());
            // Fixture: 4 features + 1 derived + 2 views + 4 ingests.
            assertTrue(response.json().contains("\"count\":11"), response.json());
            assertTrue(response.json().contains("\"last_sequence\":11"), response.json());
            assertTrue(response.json().indexOf("\"sequence\":1")
                    < response.json().indexOf("\"sequence\":11"), response.json());
            assertFalse(response.json().contains("user-42"),
                    "no entity ids in the log: " + response.json());
        }
    }

    @Test
    void filtersCombineLikeTheCli() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response byAction =
                    http.get("/audit?action=value-ingested");
            assertTrue(byAction.json().contains("\"count\":4"), byAction.json());

            FeatureStoreHttpServer.Response bySubject =
                    http.get("/audit?subject=churn@v2");
            assertTrue(bySubject.json().contains("\"count\":1"), bySubject.json());
            assertTrue(bySubject.json().contains("VIEW_PUBLISHED"), bySubject.json());

            FeatureStoreHttpServer.Response since = http.get("/audit?since=9");
            assertTrue(since.json().contains("\"count\":2"), since.json());

            FeatureStoreHttpServer.Response limited = http.get("/audit?limit=1");
            assertTrue(limited.json().contains("\"count\":1"), limited.json());
            assertTrue(limited.json().contains("\"sequence\":11"), limited.json());
        }
    }

    @Test
    void anIngestThroughTheApiIsRecorded() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response ingest = http.post("/ingest",
                    "{\"entity_id\":\"user-43\",\"feature\":\"plan\","
                            + "\"value\":\"team\",\"event_time\":\"2026-12-12T00:00:00Z\"}");
            assertEquals(201, ingest.status(), ingest.json());
            FeatureStoreHttpServer.Response audit = http.get("/audit?since=11");
            assertTrue(audit.json().contains("\"count\":1"), audit.json());
            // POST /ingest is one JSONL row through the batch path,
            // so the log records it as the batch it was.
            assertTrue(audit.json().contains("BATCH_INGESTED"), audit.json());
            assertTrue(audit.json().contains(
                    "format=jsonl total_rows=1 ingested=1 rejected=0"), audit.json());
            assertFalse(audit.json().contains("user-43"), audit.json());
        }
    }

    @Test
    void aBatchThroughTheApiIsOneSummaryEvent() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            http.post("/ingest/batch?format=jsonl",
                    "{\"entity_id\":\"user-43\",\"feature\":\"plan\",\"value\":\"team\","
                            + "\"event_time\":\"2026-12-12T00:00:00Z\"}\n"
                            + "{\"entity_id\":\"user-44\",\"feature\":\"nope\",\"value\":1,"
                            + "\"event_time\":\"2026-12-12T00:00:00Z\"}\n");
            FeatureStoreHttpServer.Response audit =
                    http.get("/audit?action=BATCH_INGESTED");
            assertTrue(audit.json().contains("\"count\":1"), audit.json());
            assertTrue(audit.json().contains(
                    "format=jsonl total_rows=2 ingested=1 rejected=1"), audit.json());
        }
    }

    @Test
    void badFiltersAre400WithTheUsualErrorShape() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response action = http.get("/audit?action=deleted");
            assertEquals(400, action.status());
            assertTrue(action.json().contains("unknown audit action"), action.json());
            assertEquals(400, http.get("/audit?since=-1").status());
            assertEquals(400, http.get("/audit?since=soon").status());
            assertEquals(400, http.get("/audit?limit=0").status());
        }
    }

    @Test
    void theLogIsReadOnlyOverHttp() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            assertEquals(405, http.post("/audit", "").status());
        }
    }
}
