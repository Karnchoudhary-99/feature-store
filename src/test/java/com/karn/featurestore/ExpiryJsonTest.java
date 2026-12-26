package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The shared expiry JSON shape: roll-up first, nulls never omitted. */
class ExpiryJsonTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DEC7 = DEC1.plus(Duration.ofDays(6));

    private FeatureStore seeded() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.ingest("user-42", "txn_count_7d", 12, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "plan", "pro", DEC1.plus(Duration.ofDays(2)));
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "txn_count_7d")));
        return store;
    }

    @Test
    void rendersRollUpRowsAndEntries() {
        String json = ExpiryJson.render(
                seeded().expiryForecast(DEC7, Duration.ofDays(5)));
        assertTrue(json.contains("\"at\":\"2026-12-07T00:00:00Z\""), json);
        assertTrue(json.contains("\"horizon_seconds\":432000"), json);
        assertTrue(json.contains("\"horizon_end\":\"2026-12-12T00:00:00Z\""),
                json);
        assertTrue(json.contains("\"view\":null"), json);
        assertTrue(json.contains("\"total_expiring\":1"), json);
        assertTrue(json.contains(
                "\"earliest_expiry\":\"2026-12-10T00:00:00Z\""), json);
        assertTrue(json.contains("\"at_risk\":[\"txn_count_7d\"]"), json);
        assertTrue(json.contains("\"name\":\"txn_count_7d\",\"derived\":false"),
                json);
        assertTrue(json.contains("\"projected_fresh\":0"), json);
        assertTrue(json.contains("\"entity_id\":\"user-42\""), json);
        assertTrue(json.contains("\"limiting_feature\":\"txn_count_7d\""), json);
        assertTrue(json.contains("\"remaining_seconds\":259200"), json);
        // plan never expires: the absent expiry is null, not omitted.
        assertTrue(json.contains("\"name\":\"plan\""), json);
        assertTrue(json.contains("\"never_expires\":1"), json);
        assertTrue(json.contains("\"earliest_expiry\":null"), json);
        assertTrue(json.contains("\"entries\":[]"), json);
    }

    @Test
    void pinnedViewNamesItselfAndSingleFeatureCarriesContext() {
        FeatureStore store = seeded();
        String pinned = ExpiryJson.render(
                store.expiryForecast("churn", 1, DEC7, Duration.ofDays(5)));
        assertTrue(pinned.contains("\"view\":\"churn@v1\""), pinned);

        String single = ExpiryJson.renderFeature(
                store.expiry("plan", DEC7, Duration.ofDays(5)),
                DEC7, Duration.ofDays(5));
        assertTrue(single.contains("\"at\":\"2026-12-07T00:00:00Z\""), single);
        assertTrue(single.contains("\"feature\":{\"name\":\"plan\""), single);
        assertTrue(single.contains("\"projected_fresh_rate\":1"), single);
    }
}
