package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class LabelFileTest {

    private static final Instant DEC_6 = Instant.parse("2026-12-06T00:00:00Z");

    @Test
    void csvAutoTypesBooleanNumericAndStringLabels() {
        List<LabelledExample> examples = LabelFile.parseCsv("""
                entity_id,event_time,label
                user-42,2026-12-06T00:00:00Z,true
                user-7,2026-12-06T00:00:00Z,2.5
                user-9,2026-12-06T00:00:00Z,churned
                """, LabelFile.LabelType.AUTO);
        assertEquals(3, examples.size());
        assertEquals(Boolean.TRUE, examples.get(0).label());
        assertEquals(2.5, examples.get(1).label());
        assertEquals("churned", examples.get(2).label());
        assertEquals(DEC_6, examples.get(0).eventTime());
    }

    @Test
    void csvHeaderMayBeInAnyOrderAndEpochSecondsAreAccepted() {
        List<LabelledExample> examples = LabelFile.parseCsv(
                "label,entity_id,event_time\ntrue,user-42," + DEC_6.getEpochSecond() + "\n",
                LabelFile.LabelType.AUTO);
        assertEquals(new LabelledExample("user-42", DEC_6, Boolean.TRUE), examples.get(0));
    }

    @Test
    void pinnedStringKeepsANumericLookingCategory() {
        List<LabelledExample> examples = LabelFile.parseCsv("""
                entity_id,event_time,label
                user-42,2026-12-06T00:00:00Z,007
                """, LabelFile.LabelType.STRING);
        assertEquals("007", examples.get(0).label());
        // The same row under AUTO is the number 7 — the guess the pin exists to prevent.
        assertEquals(7.0, LabelFile.parseCsv("""
                entity_id,event_time,label
                user-42,2026-12-06T00:00:00Z,007
                """, LabelFile.LabelType.AUTO).get(0).label());
    }

    @Test
    void pinnedTypesRejectRowsThatDoNotFit() {
        IllegalArgumentException numeric = assertThrows(IllegalArgumentException.class,
                () -> LabelFile.parseCsv("""
                        entity_id,event_time,label
                        user-42,2026-12-06T00:00:00Z,soon
                        """, LabelFile.LabelType.NUMERIC));
        assertTrue(numeric.getMessage().contains("line 2"), numeric.getMessage());
        assertThrows(IllegalArgumentException.class, () -> LabelFile.parseCsv("""
                entity_id,event_time,label
                user-42,2026-12-06T00:00:00Z,yes
                """, LabelFile.LabelType.BOOLEAN));
    }

    @Test
    void everyBadRowIsNamedAndNothingIsReturned() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> LabelFile.parseCsv("""
                        entity_id,event_time,label
                        user-42,2026-12-06T00:00:00Z,true
                        ,2026-12-06T00:00:00Z,true
                        user-7,not-a-time,false
                        user-9,2026-12-06T00:00:00Z,
                        """, LabelFile.LabelType.AUTO));
        assertTrue(e.getMessage().contains("3 bad rows"), e.getMessage());
        assertTrue(e.getMessage().contains("line 3"), e.getMessage());
        assertTrue(e.getMessage().contains("line 4"), e.getMessage());
        assertTrue(e.getMessage().contains("line 5"), e.getMessage());
        assertTrue(e.getMessage().contains("nothing exported"), e.getMessage());
    }

    @Test
    void csvHeaderMustNameExactlyTheThreeColumns() {
        assertThrows(IllegalArgumentException.class, () -> LabelFile.parseCsv(
                "entity_id,label\nuser-42,true\n", LabelFile.LabelType.AUTO));
        assertThrows(IllegalArgumentException.class, () -> LabelFile.parseCsv(
                "entity_id,event_time,label,extra\nuser-42,2026-12-06T00:00:00Z,true,x\n",
                LabelFile.LabelType.AUTO));
        assertThrows(IllegalArgumentException.class, () -> LabelFile.parseCsv(
                "", LabelFile.LabelType.AUTO));
    }

    @Test
    void headerOnlyCsvIsAnEmptySetNotAnError() {
        assertEquals(List.of(), LabelFile.parseCsv(
                "entity_id,event_time,label\n", LabelFile.LabelType.AUTO));
    }

    @Test
    void jsonlLabelsAreNativelyTyped() {
        List<LabelledExample> examples = LabelFile.parseJsonl("""
                {"entity_id":"user-42","event_time":"2026-12-06T00:00:00Z","label":true}
                {"entity_id":"user-7","event_time":%d,"label":2.5}
                {"entity_id":"user-9","event_time":"2026-12-06T00:00:00Z","label":"007"}
                """.formatted(DEC_6.getEpochSecond()), LabelFile.LabelType.AUTO);
        assertEquals(Boolean.TRUE, examples.get(0).label());
        assertEquals(2.5, examples.get(1).label());
        assertEquals(DEC_6, examples.get(1).eventTime());
        // JSONL auto never guesses: a quoted 007 stays the string.
        assertEquals("007", examples.get(2).label());
    }

    @Test
    void jsonlRejectsUnknownMissingAndNullFieldsByLine() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> LabelFile.parseJsonl("""
                        {"entity_id":"user-42","event_time":"2026-12-06T00:00:00Z","label":true,"note":"x"}
                        {"entity_id":"user-7","label":false}
                        {"entity_id":"user-9","event_time":"2026-12-06T00:00:00Z","label":null}
                        """, LabelFile.LabelType.AUTO));
        assertTrue(e.getMessage().contains("3 bad rows"), e.getMessage());
        assertTrue(e.getMessage().contains("unknown key 'note'"), e.getMessage());
        assertTrue(e.getMessage().contains("missing key 'event_time'"), e.getMessage());
        assertTrue(e.getMessage().contains("label must not be null"), e.getMessage());
    }

    @Test
    void jsonlPinnedTypeChecksNativeValues() {
        assertThrows(IllegalArgumentException.class, () -> LabelFile.parseJsonl(
                "{\"entity_id\":\"u\",\"event_time\":\"2026-12-06T00:00:00Z\",\"label\":7}",
                LabelFile.LabelType.STRING));
        assertEquals(7.0, LabelFile.parseJsonl(
                "{\"entity_id\":\"u\",\"event_time\":\"2026-12-06T00:00:00Z\",\"label\":\"7\"}",
                LabelFile.LabelType.NUMERIC).get(0).label());
    }

    @Test
    void fractionalEpochSecondsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> LabelFile.parseJsonl(
                "{\"entity_id\":\"u\",\"event_time\":1764979200.5,\"label\":true}",
                LabelFile.LabelType.AUTO));
    }

    @Test
    void unknownLabelTypeNameIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> LabelFile.LabelType.parse("categorical"));
        assertEquals(LabelFile.LabelType.NUMERIC, LabelFile.LabelType.parse("Numeric"));
    }
}
