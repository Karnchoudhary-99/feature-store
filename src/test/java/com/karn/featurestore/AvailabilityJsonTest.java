package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AvailabilityJsonTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.ingest("u1", "plan", "pro", T0);
        store.ingest("u1", "txn_count_7d", 5, T0.plus(Duration.ofDays(2)));
    }

    @Test
    void rendersRollUpRowsAndEntityRows() {
        String json = AvailabilityJson.render(
                store.availability(T0, T0.plus(Duration.ofDays(14))));
        assertTrue(json.contains("\"from\":\"2026-12-01T00:00:00Z\""), json);
        assertTrue(json.contains("\"to\":\"2026-12-15T00:00:00Z\""), json);
        assertTrue(json.contains("\"window_seconds\":1209600"), json);
        assertTrue(json.contains("\"view\":null"), json);
        assertTrue(json.contains("\"entities\":1"), json);
        assertTrue(json.contains("\"total_gaps\":2"), json);
        assertTrue(json.contains("\"gapped\":[\"txn_count_7d\"]"), json);
        assertTrue(json.contains("\"name\":\"txn_count_7d\""), json);
        assertTrue(json.contains("\"availability_rate\":0.5"), json);
        assertTrue(json.contains("\"fresh_seconds\":604800"), json);
        assertTrue(json.contains("\"missing_seconds\":172800"), json);
        assertTrue(json.contains("\"stale_seconds\":432000"), json);
        assertTrue(json.contains("\"unavailable_seconds\":0"), json);
        assertTrue(json.contains("\"longest_gap_seconds\":432000"), json);
        assertTrue(json.contains("\"entity_id\":\"u1\""), json);
        // plan never gaps; its zero longest gap still renders.
        assertTrue(json.contains("\"name\":\"plan\""), json);
        assertTrue(json.contains("\"fully_covered\":1"), json);
    }

    @Test
    void rendersPinnedViewAndSingleFeature() {
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "txn_count_7d"), "churn model"));
        String json = AvailabilityJson.render(
                store.availability("churn", 1, T0, T0.plus(Duration.ofDays(14))));
        assertTrue(json.contains("\"view\":\"churn@v1\""), json);

        String single = AvailabilityJson.renderFeature(
                store.availability("plan", T0, T0.plus(Duration.ofDays(14))),
                T0, T0.plus(Duration.ofDays(14)));
        assertTrue(single.contains("\"feature\":{"), single);
        assertTrue(single.contains("\"availability_rate\":1"), single);
        assertTrue(single.contains("\"never_fresh\":0"), single);
    }
}
