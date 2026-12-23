package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BatchIngestJsonlTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
    }

    @Test
    void ingestsNativelyTypedAndStringValues() {
        BatchIngestResult result = store.ingestJsonl("""
                {"entity_id":"user-42","feature":"txn_count_7d","value":12,"event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-42","feature":"plan","value":"pro","event_time":%d}
                {"entity_id":"user-42","feature":"is_active","value":true,"event_time":"2026-12-02T00:00:00Z"}
                {"entity_id":"user-43","feature":"txn_count_7d","value":"3.5","event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-43","feature":"is_active","value":"false","event_time":"2026-12-01T00:00:00Z"}
                """.formatted(T0.getEpochSecond()));
        assertTrue(result.allIngested(), result.summary());
        assertEquals(5, result.ingested());
        assertEquals(12.0, store.latest("user-42", "txn_count_7d").orElseThrow().value());
        assertEquals(T0, store.latest("user-42", "plan").orElseThrow().eventTime());
        assertEquals(true, store.latest("user-42", "is_active").orElseThrow().value());
        assertEquals(3.5, store.latest("user-43", "txn_count_7d").orElseThrow().value());
        assertEquals(false, store.latest("user-43", "is_active").orElseThrow().value());
    }

    @Test
    void badRowsAreReportedByLineAndGoodRowsStillLand() {
        BatchIngestResult result = store.ingestJsonl("""
                {"entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-42","feature":"plan","value":7,"event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-42","feature":"plan","value":null,"event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-42","feature":"plan","event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-42","feature":"plan","value":"team","event_time":"2026-12-01T00:00:00Z","extra":1}
                {"entity_id":42,"feature":"plan","value":"team","event_time":"2026-12-01T00:00:00Z"}
                not json at all
                {"entity_id":"user-43","feature":"plan","value":"free","event_time":"2026-12-01T00:00:00Z"}
                """);
        assertFalse(result.allIngested());
        assertEquals(8, result.totalRows());
        assertEquals(2, result.ingested());
        assertEquals(6, result.rejected());
        assertEquals(2, result.errors().get(0).line());
        assertTrue(result.errors().get(0).message().contains("CATEGORICAL"));
        assertTrue(result.errors().get(1).message().contains("must not be null"));
        assertTrue(result.errors().get(2).message().contains("missing key 'value'"));
        assertTrue(result.errors().get(3).message().contains("unknown key 'extra'"));
        assertTrue(result.errors().get(4).message().contains("'entity_id' must be a string"));
        assertEquals("pro", store.latest("user-42", "plan").orElseThrow().value());
        assertEquals("free", store.latest("user-43", "plan").orElseThrow().value());
    }

    @Test
    void stringEscapesAndUnicode() {
        BatchIngestResult result = store.ingestJsonl(
                "{\"entity_id\":\"user-42\",\"feature\":\"plan\","
                        + "\"value\":\"pro \\\"annual\\\" \\u00e9quipe\\nline\","
                        + "\"event_time\":\"2026-12-01T00:00:00Z\"}\n");
        assertTrue(result.allIngested(), result.summary());
        assertEquals("pro \"annual\" équipe\nline",
                store.latest("user-42", "plan").orElseThrow().value());
    }

    @Test
    void malformedJsonRejectsOnlyThatRow() {
        BatchIngestResult result = store.ingestJsonl("""
                {"entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-01T00:00:00Z","value":"team"}
                {"entity_id":"user-42","feature":"plan","value":{"tier":"pro"},"event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-42","feature":"txn_count_7d","value":1e999,"event_time":"2026-12-01T00:00:00Z"}
                {"entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-01T00:00:00Z"} trailing
                {"entity_id":"user-42","feature":"plan","value":"unterminated,"event_time":"2026-12-01T00:00:00Z"}

                {"entity_id":"user-42","feature":"plan","value":"team","event_time":"2026-12-01T00:00:00Z"}
                """);
        assertEquals(6, result.totalRows(), "the blank line does not count");
        assertEquals(1, result.ingested());
        assertTrue(result.errors().get(0).message().contains("duplicate key 'value'"));
        assertTrue(result.errors().get(1).message().contains("nested"));
        assertTrue(result.errors().get(2).message().contains("finite"));
        assertTrue(result.errors().get(3).message().contains("trailing"));
        assertEquals("team", store.latest("user-42", "plan").orElseThrow().value());
    }

    @Test
    void emptyInputIsAnEmptyBatch() {
        BatchIngestResult result = store.ingestJsonl("\n  \n");
        assertEquals(0, result.totalRows());
        assertTrue(result.allIngested());
        assertEquals("ingested 0/0 rows", result.summary());
    }

    @Test
    void readerOverloadsReadWholeStreams() throws Exception {
        BatchIngestResult csv = store.ingestCsv(new java.io.StringReader("""
                entity_id,feature,value,event_time
                user-42,plan,free,2026-12-01T00:00:00Z
                """));
        BatchIngestResult jsonl = store.ingestJsonl(new java.io.StringReader("""
                {"entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-10T00:00:00Z"}
                """));
        assertTrue(csv.allIngested(), csv.summary());
        assertTrue(jsonl.allIngested(), jsonl.summary());
        assertEquals("pro", store.latest("user-42", "plan").orElseThrow().value());
    }

    @Test
    void csvAndJsonlLandInTheSameHistory() {
        store.ingestCsv("""
                entity_id,feature,value,event_time
                user-42,plan,free,2026-12-01T00:00:00Z
                """);
        store.ingestJsonl("""
                {"entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-10T00:00:00Z"}
                """);
        assertEquals("free", store.asOf("user-42", "plan", T0.plus(Duration.ofDays(5)))
                .orElseThrow().value());
        assertEquals("pro", store.latest("user-42", "plan").orElseThrow().value());
    }
}
