package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CorrelationJsonTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.register(new FeatureDef("rare_score", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        for (int i = 1; i <= 4; i++) {
            store.ingest("u" + i, "txn_count_7d", i, T0);
            store.ingest("u" + i, "spend_7d", i * 10, T0);
        }
        store.ingest("u1", "rare_score", 7, T0);
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "txn_count_7d", "spend_7d", "rare_score")));
        return store;
    }

    @Test
    void reportNamesScopeSkippedAndUndefined() {
        String json = CorrelationJson.render(
                store().correlations("churn", 1, T0.plus(Duration.ofDays(1))));

        assertTrue(json.contains("\"view\":\"churn@v1\""), json);
        assertTrue(json.contains(
                "\"feature_names\":[\"txn_count_7d\",\"spend_7d\",\"rare_score\"]"),
                json);
        assertTrue(json.contains("\"skipped_features\":[\"plan\"]"), json);
        assertTrue(json.contains("\"entities\":4"), json);
        assertTrue(json.contains("\"pair_count\":3"), json);
        assertTrue(json.contains("\"undefined_count\":2"), json);
        // The defined pair: coefficients and strength present.
        assertTrue(json.contains("\"status\":\"ok\""), json);
        assertTrue(json.contains("\"pearson\":1"), json);
        assertTrue(json.contains("\"strength\":\"very_strong\""), json);
        assertTrue(json.contains("\"direction\":\"positive\""), json);
        assertTrue(json.contains("\"paired_entities\":4"), json);
        // Undefined pairs: explicit nulls beside the reason, never 0.
        assertTrue(json.contains("\"status\":\"insufficient_data\""), json);
        assertTrue(json.contains("\"pearson\":null"), json);
        assertTrue(json.contains("\"spearman\":null"), json);
        assertTrue(json.contains("\"strength\":null"), json);
    }

    @Test
    void adHocReportViewIsNullNotOmitted() {
        String json = CorrelationJson.render(
                store().correlations(T0.plus(Duration.ofDays(1))));

        assertTrue(json.contains("\"view\":null"), json);
    }

    @Test
    void standalonePairCarriesInstantAndExclusions() {
        FeatureStore store = store();
        String json = CorrelationJson.renderPairStandalone(
                store.correlation("txn_count_7d", "rare_score",
                        T0.plus(Duration.ofDays(1))));

        assertTrue(json.contains("\"at\":\"2026-12-02T00:00:00Z\""), json);
        assertTrue(json.contains("\"feature_a\":\"txn_count_7d\""), json);
        assertTrue(json.contains("\"feature_b\":\"rare_score\""), json);
        assertTrue(json.contains("\"paired_entities\":1"), json);
        assertTrue(json.contains("\"only_a\":3"), json);
        assertTrue(json.contains("\"only_b\":0"), json);
        assertTrue(json.contains("\"paired_rate\":0.25"), json);
    }
}
