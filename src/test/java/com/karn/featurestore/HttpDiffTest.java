package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.Test;

/** Diff routes over the seeded HTTP fixture. */
class HttpDiffTest {

    private static final String FROM = "2026-12-06T00:00:00Z";
    private static final String TO = "2026-12-21T00:00:00Z";

    @Test
    void adHocDiffClassifiesEntries() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response response = http.get(
                    "/entities/user-42/diff?names=txn_count_7d,plan,avg_txn_value"
                            + "&from=" + FROM + "&to=" + TO);
            assertEquals(200, response.status(), response.json());
            assertTrue(response.json().contains("\"view\":null"), response.json());
            assertTrue(response.json().contains("\"changed_count\":3"),
                    response.json());
            // txn aged out, and the derived avg with it; plan was
            // missing on Dec 6 (pro lands Dec 11) and observed after.
            assertTrue(response.json().contains(
                    "\"became_defaulted\":[\"txn_count_7d\",\"avg_txn_value\"]"),
                    response.json());
            assertTrue(response.json().contains(
                    "\"became_observed\":[\"plan\"]"), response.json());
            assertTrue(response.json().contains("\"derived\":true"),
                    response.json());
        }
    }

    @Test
    void pinnedViewDiffNamesTheVersion() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response pinned = http.get(
                    "/entities/user-42/views/churn/diff?version=2"
                            + "&from=" + FROM + "&to=" + TO);
            assertEquals(200, pinned.status(), pinned.json());
            assertTrue(pinned.json().contains("\"view\":\"churn@v2\""),
                    pinned.json());
            assertTrue(pinned.json().contains(
                    "\"feature_names\":[\"plan\",\"is_active\",\"txn_count_7d\"]"),
                    pinned.json());
            // Omitting version diffs the latest, and says which.
            FeatureStoreHttpServer.Response latest = http.get(
                    "/entities/user-42/views/churn/diff"
                            + "?from=" + FROM + "&to=" + TO);
            assertEquals(200, latest.status(), latest.json());
            assertTrue(latest.json().contains("\"view\":\"churn@v2\""),
                    latest.json());
            // An unpublished pin is a 404, never a substitute view.
            assertEquals(404, http.get(
                    "/entities/user-42/views/churn/diff?version=9"
                            + "&from=" + FROM + "&to=" + TO).status());
        }
    }

    @Test
    void unknownEntityStillDefaulted() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            FeatureStoreHttpServer.Response ghost = http.get(
                    "/entities/ghost/diff?names=plan,txn_count_7d"
                            + "&from=" + FROM + "&to=" + TO);
            assertEquals(200, ghost.status(), ghost.json());
            // The same substitutes at both ends: nothing changed.
            assertTrue(ghost.json().contains("\"changed_count\":0"),
                    ghost.json());
            assertTrue(ghost.json().contains("\"unchanged\":true"),
                    ghost.json());
            assertTrue(ghost.json().contains("\"kind\":\"still_defaulted\""),
                    ghost.json());
        }
    }

    @Test
    void missingOrReversedInstantsRefused() throws IOException {
        try (HttpTestSupport http = new HttpTestSupport()) {
            // Both ends required — never a silent "now".
            FeatureStoreHttpServer.Response noFrom = http.get(
                    "/entities/user-42/diff?names=plan&to=" + TO);
            assertEquals(400, noFrom.status(), noFrom.json());
            assertTrue(noFrom.json().contains("'from' is required"),
                    noFrom.json());
            assertEquals(400, http.get(
                    "/entities/user-42/diff?names=plan&from=" + FROM).status());
            assertEquals(400, http.get(
                    "/entities/user-42/views/churn/diff?version=1").status());
            // Reversed is refused, not swapped.
            FeatureStoreHttpServer.Response reversed = http.get(
                    "/entities/user-42/diff?names=plan"
                            + "&from=" + TO + "&to=" + FROM);
            assertEquals(400, reversed.status(), reversed.json());
            assertTrue(reversed.json().contains("from <= to"), reversed.json());
            // Bad instant and unknown feature are 400s, like explain.
            assertEquals(400, http.get(
                    "/entities/user-42/diff?names=plan"
                            + "&from=soon&to=" + TO).status());
            assertEquals(400, http.get(
                    "/entities/user-42/diff?names=txn_count"
                            + "&from=" + FROM + "&to=" + TO).status());
            assertEquals(400, http.get(
                    "/entities/user-42/diff?from=" + FROM + "&to=" + TO).status());
        }
    }
}
