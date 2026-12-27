package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The shared JSON shape: summary first, nulls explicit. */
class DiffJsonTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void rendersSummaryAndEntriesWithExplicitNulls() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerView(new FeatureView("churn", 1,
                List.of("txn_count_7d", "plan")));
        store.ingest("u1", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
        store.ingest("u1", "plan", "free", T0);
        store.ingest("u1", "plan", "pro", T0.plus(Duration.ofDays(10)));

        String json = DiffJson.render(store.diff("u1", "churn", 1,
                T0.plus(Duration.ofDays(5)), T0.plus(Duration.ofDays(20))));
        assertTrue(json.contains("\"entity_id\":\"u1\""), json);
        assertTrue(json.contains("\"view\":\"churn@v1\""), json);
        assertTrue(json.contains("\"from\":\"2026-12-06T00:00:00Z\""), json);
        assertTrue(json.contains("\"to\":\"2026-12-21T00:00:00Z\""), json);
        assertTrue(json.contains("\"changed_count\":2"), json);
        assertTrue(json.contains("\"unchanged\":false"), json);
        assertTrue(json.contains("\"became_defaulted\":[\"txn_count_7d\"]"), json);
        assertTrue(json.contains("\"became_observed\":[]"), json);
        assertTrue(json.contains("\"kind\":\"became_defaulted\""), json);
        assertTrue(json.contains("\"before_value\":12"), json);
        assertTrue(json.contains("\"after_value\":0"), json);
        assertTrue(json.contains("\"before_status\":\"fresh\""), json);
        assertTrue(json.contains("\"after_status\":\"stale\""), json);
        // No delta against a default, and a categorical entry has
        // none either — explicit nulls, never omitted fields.
        assertTrue(json.contains("\"numeric_delta\":null"), json);
        assertTrue(json.contains("\"kind\":\"value_changed\""), json);
        assertTrue(json.contains("\"before_value\":\"free\""), json);
        assertTrue(json.contains("\"after_value\":\"pro\""), json);
    }

    @Test
    void adHocDiffHasNullViewAndDelta() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.ingest("u1", "spend_7d", 100, T0);
        store.ingest("u1", "spend_7d", 130, T0.plus(Duration.ofDays(3)));
        String json = DiffJson.render(store.diff("u1", List.of("spend_7d"),
                T0.plus(Duration.ofDays(1)), T0.plus(Duration.ofDays(4))));
        assertTrue(json.contains("\"view\":null"), json);
        assertTrue(json.contains("\"kind\":\"value_changed\""), json);
        assertTrue(json.contains("\"numeric_delta\":30"), json);
        assertTrue(json.contains(
                "\"before_event_time\":\"2026-12-01T00:00:00Z\""), json);
        assertTrue(json.contains(
                "\"after_event_time\":\"2026-12-04T00:00:00Z\""), json);
    }
}
