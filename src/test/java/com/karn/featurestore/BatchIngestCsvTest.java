package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BatchIngestCsvTest {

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
    void ingestsTypedRowsInAnyColumnOrder() {
        BatchIngestResult result = store.ingestCsv("""
                value,event_time,feature,entity_id
                12,2026-12-01T00:00:00Z,txn_count_7d,user-42
                pro,2026-12-01T00:00:00Z,plan,user-42
                TRUE,2026-12-02T00:00:00Z,is_active,user-42
                """);
        assertTrue(result.allIngested(), result.summary());
        assertEquals(3, result.totalRows());
        assertEquals(12.0, store.latest("user-42", "txn_count_7d").orElseThrow().value());
        assertEquals("pro", store.latest("user-42", "plan").orElseThrow().value());
        assertEquals(true, store.latest("user-42", "is_active").orElseThrow().value());
    }

    @Test
    void badRowsAreReportedByLineAndGoodRowsStillLand() {
        BatchIngestResult result = store.ingestCsv("""
                entity_id,feature,value,event_time
                user-42,plan,pro,2026-12-01T00:00:00Z
                user-42,txn_count_7d,many,2026-12-01T00:00:00Z
                user-42,nope,1,2026-12-01T00:00:00Z
                user-42,is_active,yes,2026-12-01T00:00:00Z
                user-42,plan,team,not-a-time
                ,plan,team,2026-12-01T00:00:00Z
                user-42,plan,team
                user-43,plan,free,2026-12-01T00:00:00Z
                """);
        assertFalse(result.allIngested());
        assertEquals(8, result.totalRows());
        assertEquals(2, result.ingested());
        assertEquals(6, result.rejected());
        assertEquals("ingested 2/8 rows (6 rejected)", result.summary());
        // Header is line 1, so the first bad data row is line 3.
        assertEquals(3, result.errors().get(0).line());
        assertTrue(result.errors().get(0).message().contains("NUMERIC"));
        assertTrue(result.errors().get(1).message().contains("unknown feature 'nope'"));
        assertTrue(result.errors().get(2).message().contains("BOOLEAN"));
        assertTrue(result.errors().get(3).message().contains("event_time"));
        assertTrue(result.errors().get(5).message().contains("expected 4 fields, got 3"));
        assertEquals("pro", store.latest("user-42", "plan").orElseThrow().value(),
                "the rejected later plan rows never overwrote the good one");
        assertEquals("free", store.latest("user-43", "plan").orElseThrow().value());
    }

    @Test
    void quotedFieldsCarryCommasAndQuotes() {
        BatchIngestResult result = store.ingestCsv(
                "entity_id,feature,value,event_time\n"
                        + "user-42,plan,\"pro, annual \"\"team\"\"\",2026-12-01T00:00:00Z\n"
                        + "user-42,plan,\"unterminated,2026-12-01T00:00:00Z\n");
        assertEquals(1, result.ingested());
        assertEquals("pro, annual \"team\"",
                store.latest("user-42", "plan").orElseThrow().value());
        assertEquals(1, result.rejected());
        assertTrue(result.errors().get(0).message().contains("unterminated"));
        assertEquals(3, result.errors().get(0).line());
    }

    @Test
    void epochSecondsAndBlankLinesAndCrlf() {
        BatchIngestResult result = store.ingestCsv(
                "entity_id,feature,value,event_time\r\n"
                        + "\r\n"
                        + "user-42,txn_count_7d,7," + T0.getEpochSecond() + "\r\n"
                        + "\n");
        assertTrue(result.allIngested(), result.summary());
        assertEquals(1, result.totalRows(), "blank lines do not count as rows");
        assertEquals(T0, store.latest("user-42", "txn_count_7d").orElseThrow().eventTime());
    }

    @Test
    void headerProblemsAreFileLevelErrors() {
        assertThrows(IllegalArgumentException.class, () -> store.ingestCsv(""));
        assertThrows(IllegalArgumentException.class, () -> store.ingestCsv("  \n\n"));
        assertThrows(IllegalArgumentException.class, () -> store.ingestCsv(
                "entity_id,feature,value\nuser-42,plan,pro\n"));
        assertThrows(IllegalArgumentException.class, () -> store.ingestCsv(
                "entity_id,feature,value,when\nuser-42,plan,pro,2026-12-01T00:00:00Z\n"));
        assertThrows(IllegalArgumentException.class, () -> store.ingestCsv(
                "entity_id,entity_id,feature,value\nuser-42,user-42,plan,pro\n"));
        // Header alone is a valid, empty batch.
        BatchIngestResult empty = store.ingestCsv("entity_id,feature,value,event_time\n");
        assertEquals(0, empty.totalRows());
        assertTrue(empty.allIngested());
    }

    @Test
    void outOfOrderAndSameInstantRowsKeepStoreSemantics() {
        BatchIngestResult result = store.ingestCsv("""
                entity_id,feature,value,event_time
                user-42,plan,pro,2026-12-10T00:00:00Z
                user-42,plan,free,2026-12-01T00:00:00Z
                user-42,plan,team,2026-12-10T00:00:00Z
                """);
        assertTrue(result.allIngested(), result.summary());
        assertEquals("free", store.asOf("user-42", "plan", T0.plus(Duration.ofDays(5)))
                .orElseThrow().value(), "late-arriving old row lands at its event time");
        assertEquals("team", store.latest("user-42", "plan").orElseThrow().value(),
                "same-instant row replaces, as with single ingestion");
    }
}
