package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ValueConstraintsTest {

    @Test
    void noneIsEmptyAndAcceptsAnything() {
        ValueConstraints none = ValueConstraints.none();
        assertTrue(none.isEmpty());
        none.check("score", 1e9);
        none.check("plan", "anything");
        assertEquals("unconstrained", none.describe());
    }

    @Test
    void rangeBoundsAreInclusive() {
        ValueConstraints range = ValueConstraints.range(0.0, 1.0);
        range.check("score", 0.0);
        range.check("score", 1.0);
        range.check("score", 0.5);
        IllegalArgumentException low = assertThrows(IllegalArgumentException.class,
                () -> range.check("score", -0.001));
        assertTrue(low.getMessage().contains("below the declared minimum"), low.getMessage());
        IllegalArgumentException high = assertThrows(IllegalArgumentException.class,
                () -> range.check("score", 1.001));
        assertTrue(high.getMessage().contains("above the declared maximum"), high.getMessage());
        assertEquals("[0.0, 1.0]", range.describe());
    }

    @Test
    void openEndedRanges() {
        ValueConstraints.atLeast(0).check("txn_count_7d", 0.0);
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.atLeast(0).check("txn_count_7d", -1.0));
        ValueConstraints.atMost(100).check("pct", 100.0);
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.atMost(100).check("pct", 100.1));
        assertEquals(">= 0.0", ValueConstraints.atLeast(0).describe());
        assertEquals("<= 100.0", ValueConstraints.atMost(100).describe());
    }

    @Test
    void allowedSetIsSortedAndEnforced() {
        ValueConstraints allowed = ValueConstraints.allowed("pro", "free", "team");
        assertEquals(List.of("free", "pro", "team"), List.copyOf(allowed.allowedValues()));
        allowed.check("plan", "pro");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> allowed.check("plan", "enterprise"));
        assertTrue(e.getMessage().contains("not one of the declared values"), e.getMessage());
        assertTrue(e.getMessage().contains("free"), e.getMessage());
    }

    @Test
    void invalidDeclarationsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.range(2.0, 1.0));
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.range(Double.NaN, null));
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.range(null, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> ValueConstraints.allowed());
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.allowed("free", " "));
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.allowed("a\nb"));
    }

    @Test
    void constraintKindMustFitTheFeatureType() {
        ValueConstraints.range(0.0, 1.0).validateFor("score", FeatureType.NUMERIC);
        ValueConstraints.allowed("free").validateFor("plan", FeatureType.CATEGORICAL);
        ValueConstraints.none().validateFor("is_active", FeatureType.BOOLEAN);
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.range(0.0, 1.0)
                        .validateFor("plan", FeatureType.CATEGORICAL));
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.allowed("free")
                        .validateFor("score", FeatureType.NUMERIC));
        assertThrows(IllegalArgumentException.class,
                () -> ValueConstraints.atLeast(0)
                        .validateFor("is_active", FeatureType.BOOLEAN));
        assertThrows(IllegalArgumentException.class,
                () -> new ValueConstraints(0.0, 1.0, Set.of("free"))
                        .validateFor("score", FeatureType.NUMERIC));
    }

    @Test
    void allowedValuesAreImmutable() {
        ValueConstraints allowed = ValueConstraints.allowed("free", "pro");
        assertThrows(UnsupportedOperationException.class,
                () -> allowed.allowedValues().add("team"));
        assertFalse(allowed.isEmpty());
    }
}
