package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The shared explanation JSON shape the CLI and HTTP both render. */
class ExplanationJsonTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "avg_txn_value")));
        store.ingest("user-42", "plan", "pro", T0.plus(Duration.ofDays(10)));
        store.ingest("user-42", "spend_7d", 120, T0.plus(Duration.ofDays(2)));
        store.ingest("user-42", "txn_count_7d", 12, T0.plus(Duration.ofDays(2)));
    }

    @Test
    void summaryLeadsAndEntriesFollowInServingOrder() {
        String json = ExplanationJson.render(store.explain(
                "user-42", "churn", 1, T0.plus(Duration.ofDays(20))));
        assertTrue(json.startsWith(
                "{\"entity_id\":\"user-42\",\"view\":\"churn@v1\","
                        + "\"at\":\"2026-12-21T00:00:00Z\","
                        + "\"feature_names\":[\"plan\",\"avg_txn_value\"],"
                        + "\"observed_count\":1,\"fully_observed\":false,"
                        + "\"defaulted\":[\"avg_txn_value\"],\"entries\":["),
                json);
        assertTrue(json.indexOf("\"feature\":\"plan\"")
                < json.indexOf("\"feature\":\"avg_txn_value\""), json);
    }

    @Test
    void staleDerivedEntryNestsItsInputsWithNullsForAbsentFacts() {
        String json = ExplanationJson.render(store.explain(
                "user-42", List.of("avg_txn_value"),
                T0.plus(Duration.ofDays(20))));
        // Ad-hoc list: view is null, not omitted.
        assertTrue(json.contains("\"view\":null"), json);
        assertTrue(json.contains("\"feature\":\"avg_txn_value\","
                + "\"status\":\"stale\",\"value\":0,\"observed_value\":null,"
                + "\"default_value\":0,\"defaulted\":true,\"derived\":true,"
                + "\"deprecated\":false,\"event_time\":null,"
                + "\"age_seconds\":null,\"ttl_seconds\":null,"
                + "\"expires_at\":\"2026-12-10T00:00:00Z\","
                + "\"next_event_time\":null"), json);
        // Inputs nested with their own event, age and TTL in seconds.
        assertTrue(json.contains("\"inputs\":[{\"feature\":\"spend_7d\","
                + "\"status\":\"stale\",\"value\":0,\"observed_value\":120,"
                + "\"default_value\":0,\"defaulted\":true,\"derived\":false,"
                + "\"deprecated\":false,"
                + "\"event_time\":\"2026-12-03T00:00:00Z\","
                + "\"age_seconds\":1555200,\"ttl_seconds\":604800,"
                + "\"expires_at\":\"2026-12-10T00:00:00Z\","
                + "\"next_event_time\":null"), json);
    }

    @Test
    void freshEntryRendersValueAgeAndExpiry() {
        String json = ExplanationJson.renderEntry(store.explain(
                "user-42", "txn_count_7d", T0.plus(Duration.ofDays(5))));
        assertTrue(json.contains("\"status\":\"fresh\",\"value\":12,"
                + "\"observed_value\":12,\"default_value\":0,"
                + "\"defaulted\":false"), json);
        assertTrue(json.contains("\"age_seconds\":259200"), json);
        assertTrue(json.contains("\"expires_at\":\"2026-12-10T00:00:00Z\""),
                json);
        assertTrue(json.endsWith("\"inputs\":[]}"), json);
    }

    @Test
    void missingEntryRendersEveryAbsentFactAsNull() {
        FeatureExplanation missing = store.explain(
                "ghost", "plan", T0.plus(Duration.ofDays(5)));
        String json = ExplanationJson.renderEntry(missing);
        assertEquals("{\"feature\":\"plan\",\"status\":\"missing\","
                + "\"value\":\"free\",\"observed_value\":null,"
                + "\"default_value\":\"free\",\"defaulted\":true,"
                + "\"derived\":false,\"deprecated\":false,"
                + "\"event_time\":null,\"age_seconds\":null,"
                + "\"ttl_seconds\":null,\"expires_at\":null,"
                + "\"next_event_time\":null,\"detail\":\"no value recorded "
                + "at or before 2026-12-06T00:00:00Z; default served\","
                + "\"inputs\":[]}", json);
    }
}
