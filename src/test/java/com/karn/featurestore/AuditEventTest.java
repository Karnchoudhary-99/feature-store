package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The audit record itself: sequence from 1, a detail always, a subject only when safe. */
class AuditEventTest {

    @Test
    void carriesSequenceActionSubjectAndDetail() {
        AuditEvent event = new AuditEvent(
                3, AuditAction.VIEW_PUBLISHED, "churn@v2", "features=plan,txn_count_7d");
        assertEquals(3, event.sequence());
        assertEquals(AuditAction.VIEW_PUBLISHED, event.action());
        assertEquals("churn@v2", event.subject());
        assertTrue(event.hasSubject());
        assertEquals("#3 VIEW_PUBLISHED churn@v2 — features=plan,txn_count_7d",
                event.summary());
    }

    @Test
    void aSubjectlessEventNamesNobody() {
        AuditEvent event = new AuditEvent(
                9, AuditAction.ENTITY_ERASED, null, "existed=true values_removed=4");
        assertFalse(event.hasSubject());
        assertEquals("#9 ENTITY_ERASED — existed=true values_removed=4", event.summary());
    }

    @Test
    void sequenceStartsAtOneAndDetailIsRequired() {
        assertThrows(IllegalArgumentException.class,
                () -> new AuditEvent(0, AuditAction.FEATURE_REGISTERED, "plan", "type=X"));
        assertThrows(IllegalArgumentException.class,
                () -> new AuditEvent(1, AuditAction.FEATURE_REGISTERED, "plan", "  "));
        assertEquals("why", new AuditEvent(
                1, AuditAction.FEATURE_REGISTERED, "plan", "  why  ").detail());
    }

    @Test
    void blankSubjectIsRejectedInFavourOfNull() {
        assertThrows(IllegalArgumentException.class,
                () -> new AuditEvent(1, AuditAction.ENTITY_ERASED, " ", "existed=false"));
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class,
                () -> new AuditEvent(1, null, "plan", "type=X"));
        assertThrows(NullPointerException.class,
                () -> new AuditEvent(1, AuditAction.FEATURE_REGISTERED, "plan", null));
    }

    @Test
    void actionNamesParseCaseAndHyphenInsensitively() {
        assertEquals(AuditAction.FEATURE_REGISTERED, AuditAction.parse("feature-registered"));
        assertEquals(AuditAction.FEATURE_REGISTERED, AuditAction.parse("FEATURE_REGISTERED"));
        assertEquals(AuditAction.HISTORY_COMPACTED, AuditAction.parse(" History_Compacted "));
    }

    @Test
    void anUnknownActionListsTheValidOnes() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AuditAction.parse("feature-deleted"));
        assertTrue(e.getMessage().contains("unknown audit action 'feature-deleted'"));
        assertTrue(e.getMessage().contains("FEATURE_REGISTERED"));
        assertTrue(e.getMessage().contains("ENTITY_ERASED"));
    }
}
