package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The shared audit JSON shape the CLI and HTTP both render. */
class AuditJsonTest {

    @Test
    void rendersOneEvent() {
        assertEquals(
                "{\"sequence\":3,\"action\":\"VIEW_PUBLISHED\","
                        + "\"subject\":\"churn@v2\",\"detail\":\"features=plan\"}",
                AuditJson.render(new AuditEvent(
                        3, AuditAction.VIEW_PUBLISHED, "churn@v2", "features=plan")));
    }

    @Test
    void aSubjectlessEventRendersNullNotMissing() {
        assertEquals(
                "{\"sequence\":9,\"action\":\"ENTITY_ERASED\",\"subject\":null,"
                        + "\"detail\":\"existed=true values_removed=4\"}",
                AuditJson.render(new AuditEvent(
                        9, AuditAction.ENTITY_ERASED, null,
                        "existed=true values_removed=4")));
    }

    @Test
    void aListLeadsWithCountAndLastSequence() {
        String json = AuditJson.renderList(List.of(
                new AuditEvent(4, AuditAction.FEATURE_REGISTERED, "plan", "type=X"),
                new AuditEvent(7, AuditAction.VALUE_INGESTED, "plan", "event_time=T")));
        assertEquals(
                "{\"count\":2,\"last_sequence\":7,\"events\":["
                        + "{\"sequence\":4,\"action\":\"FEATURE_REGISTERED\","
                        + "\"subject\":\"plan\",\"detail\":\"type=X\"},"
                        + "{\"sequence\":7,\"action\":\"VALUE_INGESTED\","
                        + "\"subject\":\"plan\",\"detail\":\"event_time=T\"}]}",
                json);
    }

    @Test
    void anEmptyListStillReportsZero() {
        assertEquals("{\"count\":0,\"last_sequence\":0,\"events\":[]}",
                AuditJson.renderList(List.of()));
    }

    @Test
    void detailsWithQuotesAreEscaped() {
        String json = AuditJson.render(new AuditEvent(
                1, AuditAction.FEATURE_DEPRECATED, "plan", "reason=say \"why\""));
        assertEquals(
                "{\"sequence\":1,\"action\":\"FEATURE_DEPRECATED\","
                        + "\"subject\":\"plan\",\"detail\":\"reason=say \\\"why\\\"\"}",
                json);
    }
}
