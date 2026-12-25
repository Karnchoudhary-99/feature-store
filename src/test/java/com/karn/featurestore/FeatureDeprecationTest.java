package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The deprecation record itself: a reason is mandatory, a replacement optional. */
class FeatureDeprecationTest {

    private static final Instant AT = Instant.parse("2026-12-25T00:00:00Z");

    @Test
    void carriesFeatureReasonReplacementAndInstant() {
        FeatureDeprecation deprecation = new FeatureDeprecation(
                "txn_count_7d", "superseded by the 28-day window", "txn_count_28d", AT);
        assertEquals("txn_count_7d", deprecation.feature());
        assertEquals("superseded by the 28-day window", deprecation.reason());
        assertEquals("txn_count_28d", deprecation.replacement());
        assertEquals(AT, deprecation.deprecatedAt());
        assertTrue(deprecation.hasReplacement());
        assertTrue(deprecation.summary().contains("use 'txn_count_28d' instead"));
    }

    @Test
    void noReplacementIsAPlainRetirement() {
        FeatureDeprecation deprecation =
                new FeatureDeprecation("legacy_score", "pipeline retired", null, AT);
        assertFalse(deprecation.hasReplacement());
        assertTrue(deprecation.summary().contains("(no replacement)"));
    }

    @Test
    void reasonIsRequiredAndTrimmed() {
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDeprecation("plan", "  ", null, AT));
        assertEquals("why", new FeatureDeprecation("plan", "  why  ", null, AT).reason());
    }

    @Test
    void blankFeatureAndBlankReplacementAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDeprecation(" ", "why", null, AT));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDeprecation("plan", "why", " ", AT));
    }

    @Test
    void aFeatureCannotReplaceItself() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new FeatureDeprecation("plan", "why", "plan", AT));
        assertTrue(e.getMessage().contains("its own replacement"));
    }

    @Test
    void nullsAreRejected() {
        assertThrows(NullPointerException.class,
                () -> new FeatureDeprecation(null, "why", null, AT));
        assertThrows(NullPointerException.class,
                () -> new FeatureDeprecation("plan", null, null, AT));
        assertThrows(NullPointerException.class,
                () -> new FeatureDeprecation("plan", "why", null, null));
    }
}
