package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class HttpConstraintsTest {

    private HttpTestSupport http() throws Exception {
        HttpTestSupport http = new HttpTestSupport();
        http.store.register(new FeatureDef("score", FeatureType.NUMERIC, 0,
                Duration.ofDays(1), ValueConstraints.range(0.0, 1.0)));
        http.store.register(new FeatureDef("tier", FeatureType.CATEGORICAL, "free",
                ValueConstraints.allowed("free", "pro")));
        return http;
    }

    @Test
    void discoveryExposesDeclaredDomains() throws Exception {
        try (HttpTestSupport http = http()) {
            FeatureStoreHttpServer.Response score = http.get("/features/score");
            assertEquals(200, score.status());
            assertTrue(score.json().contains("\"constraints\":{\"min\":0,\"max\":1}"),
                    score.json());

            FeatureStoreHttpServer.Response tier = http.get("/features/tier");
            assertTrue(tier.json().contains("\"allowed\":[\"free\",\"pro\"]"), tier.json());

            FeatureStoreHttpServer.Response plain = http.get("/features/plan");
            assertTrue(plain.json().contains("\"constraints\":null"), plain.json());
        }
    }

    @Test
    void outOfDomainIngestIs400AndBatchReportsTheRow() throws Exception {
        try (HttpTestSupport http = http()) {
            FeatureStoreHttpServer.Response bad = http.post("/ingest",
                    "{\"entity_id\":\"u1\",\"feature\":\"score\",\"value\":7.5,"
                            + "\"event_time\":\"2026-12-01T00:00:00Z\"}");
            assertEquals(400, bad.status());
            assertTrue(bad.json().contains("declared maximum"), bad.json());

            FeatureStoreHttpServer.Response batch = http.post(
                    "/ingest/batch?format=jsonl",
                    "{\"entity_id\":\"u1\",\"feature\":\"tier\",\"value\":\"enterprise\","
                            + "\"event_time\":\"2026-12-01T00:00:00Z\"}\n"
                            + "{\"entity_id\":\"u1\",\"feature\":\"tier\",\"value\":\"pro\","
                            + "\"event_time\":\"2026-12-01T00:00:00Z\"}\n");
            assertEquals(200, batch.status());
            assertTrue(batch.json().contains("\"ingested\":1"), batch.json());
            assertTrue(batch.json().contains("declared values"), batch.json());
        }
    }
}
