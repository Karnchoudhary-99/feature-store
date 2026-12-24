package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SnapshotRestoreTest {

    private static final String HEADER =
            "{\"kind\":\"header\",\"format\":\"feature-store-snapshot\",\"version\":1}\n";
    private static final String PLAN =
            "{\"kind\":\"feature\",\"name\":\"plan\",\"type\":\"CATEGORICAL\","
                    + "\"default\":\"free\",\"ttl\":null}\n";
    private static final String END_1_0_0_0_0 =
            "{\"kind\":\"end\",\"features\":1,\"derived\":0,\"views\":0,"
                    + "\"values\":0,\"entities\":0}\n";

    private static void assertCorrupt(String snapshot, String messagePart) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(e.getMessage().contains(messagePart),
                () -> "expected '" + messagePart + "' in: " + e.getMessage());
    }

    @Test
    void missingOrWrongHeaderIsRefused() {
        assertCorrupt("", "empty");
        assertCorrupt(PLAN + END_1_0_0_0_0, "line 1");
        assertCorrupt("{\"kind\":\"header\",\"format\":\"other\",\"version\":1}\n",
                "not a feature-store-snapshot");
        assertCorrupt("{\"kind\":\"header\",\"format\":\"feature-store-snapshot\","
                + "\"version\":2}\n", "unsupported snapshot version 2");
    }

    @Test
    void truncatedSnapshotIsRefused() {
        assertCorrupt(HEADER + PLAN, "no closing 'end' line");
        // Counts that disagree with the body: edited or truncated.
        assertCorrupt(HEADER + PLAN
                + "{\"kind\":\"end\",\"features\":2,\"derived\":0,\"views\":0,"
                + "\"values\":0,\"entities\":0}\n", "do not match");
        assertCorrupt(HEADER + PLAN + END_1_0_0_0_0 + PLAN, "after the closing 'end' line");
    }

    @Test
    void unknownKindAndExtraFieldsAreRefusedWithLineNumbers() {
        assertCorrupt(HEADER + "{\"kind\":\"mystery\"}\n", "line 2: unknown line kind");
        assertCorrupt(HEADER
                + "{\"kind\":\"feature\",\"name\":\"plan\",\"type\":\"CATEGORICAL\","
                + "\"default\":\"free\",\"ttl\":null,\"surprise\":1}\n",
                "line 2: expected exactly the fields");
        assertCorrupt(HEADER + "not json\n", "line 2");
    }

    @Test
    void outOfOrderSectionsAreRefused() {
        String value = "{\"kind\":\"value\",\"entity_id\":\"u1\",\"feature\":\"plan\","
                + "\"value\":\"pro\",\"event_time\":\"2026-12-01T00:00:00Z\"}\n";
        String view = "{\"kind\":\"view\",\"name\":\"churn\",\"version\":1,"
                + "\"features\":\"plan\",\"description\":\"\"}\n";
        assertCorrupt(HEADER + PLAN + value + view, "line 4: 'view' line out of order");
        assertCorrupt(HEADER + PLAN + value + PLAN, "line 4: 'feature' line out of order");
    }

    @Test
    void badValuesAreRefusedWithLineNumbers() {
        String end = "{\"kind\":\"end\",\"features\":1,\"derived\":0,\"views\":0,"
                + "\"values\":1,\"entities\":1}\n";
        assertCorrupt(HEADER + PLAN
                + "{\"kind\":\"value\",\"entity_id\":\"u1\",\"feature\":\"nope\","
                + "\"value\":\"pro\",\"event_time\":\"2026-12-01T00:00:00Z\"}\n" + end,
                "line 3");
        assertCorrupt(HEADER + PLAN
                + "{\"kind\":\"value\",\"entity_id\":\"u1\",\"feature\":\"plan\","
                + "\"value\":42,\"event_time\":\"2026-12-01T00:00:00Z\"}\n" + end,
                "line 3");
        assertCorrupt(HEADER + PLAN
                + "{\"kind\":\"value\",\"entity_id\":\"u1\",\"feature\":\"plan\","
                + "\"value\":\"pro\",\"event_time\":\"yesterday\"}\n" + end,
                "not an ISO-8601 instant");
    }

    @Test
    void duplicateValueAtOneInstantIsRefused() {
        String value = "{\"kind\":\"value\",\"entity_id\":\"u1\",\"feature\":\"plan\","
                + "\"value\":\"pro\",\"event_time\":\"2026-12-01T00:00:00Z\"}\n";
        assertCorrupt(HEADER + PLAN + value + value, "duplicate value");
    }

    @Test
    void duplicateDefinitionIsRefused() {
        assertCorrupt(HEADER + PLAN + PLAN, "already registered");
    }

    @Test
    void derivedFeatureNeedsItsTransformationSupplied() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        String snapshot = StoreSnapshot.capture(store);

        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertTrue(missing.getMessage().contains("avg_txn_value"), missing.getMessage());
        assertTrue(missing.getMessage().contains("transformation"), missing.getMessage());

        // A transformation for a feature the snapshot does not declare
        // is a typo until proven otherwise.
        IllegalArgumentException extra = assertThrows(IllegalArgumentException.class,
                () -> StoreSnapshot.restore(snapshot, Map.of(
                        "avg_txn_value", Transformations.ratio("spend_7d", "txn_count_7d"),
                        "avg_txn_valeu", Transformations.ratio("spend_7d", "txn_count_7d"))));
        assertTrue(extra.getMessage().contains("avg_txn_valeu"), extra.getMessage());
    }

    @Test
    void restoredStoreKeepsWorking() {
        FeatureStore back = StoreSnapshot.restore(HEADER + PLAN + END_1_0_0_0_0);
        back.ingest("u1", "plan", "pro", Instant.parse("2026-12-01T00:00:00Z"));
        assertTrue(back.latest("u1", "plan").isPresent());
    }
}
