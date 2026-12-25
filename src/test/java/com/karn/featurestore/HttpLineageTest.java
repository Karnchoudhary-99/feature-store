package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class HttpLineageTest {

    @Test
    void derivedFeatureLineageOverHttp() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response =
                    http.get("/features/avg_txn_value/lineage");
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"feature\":\"avg_txn_value\""),
                    response.json());
            assertTrue(response.json().contains("\"derived\":true"), response.json());
            assertTrue(response.json().contains("\"depth\":1"), response.json());
            assertTrue(response.json().contains(
                    "\"direct_inputs\":[\"spend_7d\",\"txn_count_7d\"]"), response.json());
            // Transitive/raw inputs are in registration order
            // (txn_count_7d registered before spend_7d here),
            // unlike direct_inputs, which keep declared order.
            assertTrue(response.json().contains(
                    "\"raw_inputs\":[\"txn_count_7d\",\"spend_7d\"]"), response.json());
            assertTrue(response.json().contains("\"transitive_dependents\":[]"),
                    response.json());
        }
    }

    @Test
    void rawFeatureShowsDependentsAndAffectedViews() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response txn =
                    http.get("/features/txn_count_7d/lineage");
            assertEquals(200, txn.status(), txn.json());
            assertTrue(txn.json().contains("\"derived\":false"), txn.json());
            assertTrue(txn.json().contains(
                    "\"direct_dependents\":[\"avg_txn_value\"]"), txn.json());
            assertTrue(txn.json().contains("\"id\":\"churn@v2\""), txn.json());
            assertTrue(txn.json().contains("\"via_features\":[\"txn_count_7d\"]"),
                    txn.json());

            // spend_7d is load-bearing through avg_txn_value even
            // though no view names either of them.
            FeatureStoreHttpServer.Response spend =
                    http.get("/features/spend_7d/lineage");
            assertTrue(spend.json().contains(
                    "\"transitive_dependents\":[\"avg_txn_value\"]"), spend.json());
            assertTrue(spend.json().contains("\"direct_views\":[]"), spend.json());
            assertTrue(spend.json().contains("\"affected_views\":[]"), spend.json());
        }
    }

    @Test
    void unknownFeatureLineageIs404AndWrongMethodIs405() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response unknown = http.get("/features/nope/lineage");
            assertEquals(404, unknown.status(), unknown.json());
            assertTrue(unknown.json().contains("unknown feature 'nope'"),
                    unknown.json());

            assertEquals(405, http.post("/features/plan/lineage", "").status());
            assertEquals(404, http.get("/features/plan/bogus").status());
        }
    }
}
