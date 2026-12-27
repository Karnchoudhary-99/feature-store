package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Correlation routes over the seeded HTTP fixture. */
class HttpCorrelationTest {

    private static final String AT = "2026-12-04T00:00:00Z";

    /** Adds a cohort whose spend is exactly ten times its txn count. */
    private static void seedCohort(HttpTestSupport http) {
        for (int i = 1; i <= 4; i++) {
            http.store.ingest("u" + i, "txn_count_7d", i,
                    HttpTestSupport.DEC1.plus(Duration.ofDays(2)));
            http.store.ingest("u" + i, "spend_7d", i * 10,
                    HttpTestSupport.DEC1.plus(Duration.ofDays(2)));
        }
    }

    @Test
    void wholeStoreReportPairsNumericAndNamesSkipped() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            seedCohort(http);
            FeatureStoreHttpServer.Response response =
                    http.get("/correlation?at=" + AT);

            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"view\":null"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"skipped_features\":[\"plan\",\"is_active\"]"),
                    response.json());
            // txn/spend and the derived avg (constant 10 across the
            // cohort, so its pairs are undefined-constant, named).
            assertTrue(response.json().contains("\"pearson\":1"),
                    response.json());
            assertTrue(response.json().contains("\"status\":\"constant\""),
                    response.json());
            assertTrue(response.json().contains("\"pearson\":null"),
                    response.json());
        }
    }

    @Test
    void pairRouteJudgesOnePair() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            seedCohort(http);
            FeatureStoreHttpServer.Response response = http.get(
                    "/correlation/pair?a=txn_count_7d&b=spend_7d&at=" + AT);

            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains(
                    "\"feature_a\":\"txn_count_7d\""), response.json());
            // user-42 (12, 120) joins the cohort on the same line.
            assertTrue(response.json().contains("\"paired_entities\":5"),
                    response.json());
            assertTrue(response.json().contains("\"pearson\":1"),
                    response.json());
        }
    }

    @Test
    void namesAndViewScopes() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            seedCohort(http);
            FeatureStoreHttpServer.Response names = http.get(
                    "/correlation?names=spend_7d,plan,txn_count_7d&at=" + AT);
            assertEquals(200, names.status(), names.json());
            assertTrue(names.json().contains(
                    "\"feature_names\":[\"spend_7d\",\"txn_count_7d\"]"),
                    names.json());
            assertTrue(names.json().contains(
                    "\"skipped_features\":[\"plan\"]"), names.json());

            FeatureStoreHttpServer.Response view = http.get(
                    "/correlation?view=churn&version=2&at=" + AT);
            assertEquals(200, view.status(), view.json());
            assertTrue(view.json().contains("\"view\":\"churn@v2\""),
                    view.json());
            // churn@v2 pins one numeric feature: no pairs.
            assertTrue(view.json().contains("\"pair_count\":0"),
                    view.json());
        }
    }

    @Test
    void refusalsCarryTheRightStatus() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            // Unknown feature on the pair route: 404, like discovery.
            assertEquals(404, http.get(
                    "/correlation/pair?a=txn_count_7d&b=nope&at=" + AT)
                    .status());
            // Missing side: 400.
            assertEquals(400, http.get(
                    "/correlation/pair?a=txn_count_7d&at=" + AT).status());
            // Non-numeric side: 400 naming the refusal.
            FeatureStoreHttpServer.Response plan = http.get(
                    "/correlation/pair?a=txn_count_7d&b=plan&at=" + AT);
            assertEquals(400, plan.status(), plan.json());
            assertTrue(plan.json().contains("correlation needs numeric"),
                    plan.json());
            // Self-pair: 400.
            assertEquals(400, http.get(
                    "/correlation/pair?a=spend_7d&b=spend_7d&at=" + AT)
                    .status());
            // Both scopes at once: 400. Unpublished pin: 404.
            assertEquals(400, http.get(
                    "/correlation?names=spend_7d&view=churn&at=" + AT)
                    .status());
            assertEquals(404, http.get(
                    "/correlation?view=churn&version=99&at=" + AT).status());
            // No such sub-route.
            assertEquals(404, http.get("/correlation/nope?at=" + AT).status());
        }
    }
}
