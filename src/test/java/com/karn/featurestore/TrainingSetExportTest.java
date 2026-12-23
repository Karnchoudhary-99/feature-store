package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrainingSetExportTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");

    private TrainingSet set() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.ingest("user-42", "plan", "pro, annual", DEC1);
        store.ingest("user-42", "txn_count_7d", 12.5, DEC1);
        store.registerView(new FeatureView("churn", 1, List.of("plan", "txn_count_7d")));
        return store.trainingSet("churn", 1, List.of(
                new LabelledExample("user-42", DEC1.plus(Duration.ofDays(1)), true),
                new LabelledExample("user-99", DEC1.plus(Duration.ofDays(1)), false)));
    }

    @Test
    void csvHasHeaderViewOrderAndQuoting() {
        String csv = TrainingSetExport.toCsv(set());
        String[] lines = csv.split("\n");
        assertEquals("entity_id,event_time,label,plan,txn_count_7d,defaulted_features", lines[0]);
        assertEquals("user-42,2026-12-02T00:00:00Z,true,\"pro, annual\",12.5,", lines[1]);
        assertEquals("user-99,2026-12-02T00:00:00Z,false,free,0,plan;txn_count_7d", lines[2]);
    }

    @Test
    void jsonlIsNativelyTypedWithDefaultedArray() {
        String[] lines = TrainingSetExport.toJsonl(set()).split("\n");
        assertEquals("{\"entity_id\":\"user-42\",\"event_time\":\"2026-12-02T00:00:00Z\","
                + "\"label\":true,\"plan\":\"pro, annual\",\"txn_count_7d\":12.5,"
                + "\"defaulted_features\":[]}", lines[0]);
        assertEquals("{\"entity_id\":\"user-99\",\"event_time\":\"2026-12-02T00:00:00Z\","
                + "\"label\":false,\"plan\":\"free\",\"txn_count_7d\":0,"
                + "\"defaulted_features\":[\"plan\",\"txn_count_7d\"]}", lines[1]);
    }

    @Test
    void jsonlEscapesStringsAndCsvDoublesQuotes() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("note", FeatureType.CATEGORICAL, "none"));
        store.ingest("u\"1", "note", "said \"hi\"\nbye", DEC1);
        TrainingSet set = store.trainingSet(List.of("note"),
                List.of(new LabelledExample("u\"1", DEC1, "a\\b")));
        String jsonl = TrainingSetExport.toJsonl(set);
        assertTrue(jsonl.contains("\"entity_id\":\"u\\\"1\""), jsonl);
        assertTrue(jsonl.contains("\"label\":\"a\\\\b\""), jsonl);
        assertTrue(jsonl.contains("\"note\":\"said \\\"hi\\\"\\nbye\""), jsonl);
        String csv = TrainingSetExport.toCsv(set);
        assertTrue(csv.contains("\"u\"\"1\""), csv);
    }

    @Test
    void emptySetExportsHeaderOnlyCsvAndEmptyJsonl() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        TrainingSet empty = store.trainingSet(List.of("plan"), List.of());
        assertEquals("entity_id,event_time,label,plan,defaulted_features\n",
                TrainingSetExport.toCsv(empty));
        assertEquals("", TrainingSetExport.toJsonl(empty));
    }
}
