package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HttpIngestTest {

    @Test
    void ingestsOneRowAndServesItBack() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response created = http.post("/ingest",
                    "{\"entity_id\":\"user-7\",\"feature\":\"plan\",\"value\":\"team\","
                            + "\"event_time\":\"2026-12-03T00:00:00Z\"}");
            assertEquals(201, created.status());
            assertEquals("{\"ingested\":1}", created.json());

            FeatureStoreHttpServer.Response served = http.get(
                    "/entities/user-7/features?names=plan&at=2026-12-04T00:00:00Z");
            assertTrue(served.json().contains("\"plan\":\"team\""));
            assertTrue(served.json().contains("\"defaulted\":[]"));
        }
    }

    @Test
    void rejectsBadSingleRowsWithTheReason() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            // Derived features cannot be ingested, over HTTP either.
            FeatureStoreHttpServer.Response derived = http.post("/ingest",
                    "{\"entity_id\":\"user-7\",\"feature\":\"avg_txn_value\",\"value\":3,"
                            + "\"event_time\":\"2026-12-03T00:00:00Z\"}");
            assertEquals(400, derived.status());
            assertTrue(derived.json().contains("derived"));

            FeatureStoreHttpServer.Response typo = http.post("/ingest",
                    "{\"entity_id\":\"user-7\",\"feature\":\"plan\",\"valu\":\"team\","
                            + "\"event_time\":\"2026-12-03T00:00:00Z\"}");
            assertEquals(400, typo.status());

            FeatureStoreHttpServer.Response twoRows = http.post("/ingest",
                    "{\"entity_id\":\"user-7\",\"feature\":\"plan\",\"value\":\"team\","
                            + "\"event_time\":\"2026-12-03T00:00:00Z\"}\n"
                            + "{\"entity_id\":\"user-7\",\"feature\":\"is_active\","
                            + "\"value\":true,\"event_time\":\"2026-12-03T00:00:00Z\"}");
            assertEquals(400, twoRows.status());
            assertTrue(twoRows.json().contains("/ingest/batch"));

            assertEquals(400, http.post("/ingest", "").status());
            assertEquals(400, http.post("/ingest", "not json").status());
        }
    }

    @Test
    void batchJsonlLandsGoodRowsAndReportsBadOnes() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.post("/ingest/batch",
                    "{\"entity_id\":\"user-8\",\"feature\":\"plan\",\"value\":\"pro\","
                            + "\"event_time\":\"2026-12-03T00:00:00Z\"}\n"
                            + "{\"entity_id\":\"user-8\",\"feature\":\"txn_count_7d\","
                            + "\"value\":\"many\",\"event_time\":\"2026-12-03T00:00:00Z\"}\n"
                            + "{\"entity_id\":\"user-8\",\"feature\":\"is_active\","
                            + "\"value\":true,\"event_time\":\"2026-12-03T00:00:00Z\"}\n");
            assertEquals(200, response.status());
            assertTrue(response.json().contains(
                    "\"total\":3,\"ingested\":2,\"rejected\":1"));
            assertTrue(response.json().contains("\"line\":2"));

            FeatureStoreHttpServer.Response served = http.get(
                    "/entities/user-8/features?names=plan,is_active"
                            + "&at=2026-12-04T00:00:00Z");
            assertTrue(served.json().contains("\"plan\":\"pro\",\"is_active\":true"));
        }
    }

    @Test
    void batchCsvAndUnknownFormat() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.post("/ingest/batch?format=csv",
                    "entity_id,feature,value,event_time\n"
                            + "user-9,plan,free,2026-12-01T00:00:00Z\n"
                            + "user-9,txn_count_7d,many,2026-12-03T00:00:00Z\n");
            assertEquals(200, response.status());
            assertTrue(response.json().contains(
                    "\"total\":2,\"ingested\":1,\"rejected\":1"));
            assertTrue(response.json().contains("\"line\":3"));

            // A bad CSV header is a file-level error, not per-row.
            assertEquals(400, http.post("/ingest/batch?format=csv",
                    "entity,feature,value,event_time\n").status());
            assertEquals(400, http.post("/ingest/batch?format=xml", "x").status());
        }
    }

    @Test
    void oversizedBodyIs413() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            String huge = "x".repeat(FeatureStoreHttpServer.MAX_BODY_BYTES + 1);
            assertEquals(413, http.post("/ingest/batch", huge).status());
        }
    }
}
