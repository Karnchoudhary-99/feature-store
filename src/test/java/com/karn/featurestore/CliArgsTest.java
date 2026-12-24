package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class CliArgsTest {

    private static final Set<String> VALUED = Set.of("store", "name", "at");
    private static final Set<String> BOOLEAN = Set.of("force");

    private CliArgs parse(String... args) {
        return CliArgs.parse(args, VALUED, BOOLEAN);
    }

    @Test
    void parsesSpaceAndEqualsForms() {
        CliArgs args = parse("--store", "s.jsonl", "--name=plan", "--force");
        assertEquals("s.jsonl", args.require("store"));
        assertEquals("plan", args.get("name"));
        assertTrue(args.has("force"));
        assertNull(args.get("at"));
        assertEquals("fallback", args.getOrDefault("at", "fallback"));
    }

    @Test
    void valueMayContainEqualsAndLeadingDashes() {
        CliArgs args = parse("--name", "a=b", "--at=-5");
        assertEquals("a=b", args.require("name"));
        assertEquals("-5", args.require("at"));
    }

    @Test
    void unknownFlagIsRejected() {
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> parse("--bogus", "x"));
        assertTrue(e.getMessage().contains("unknown flag --bogus"), e.getMessage());
    }

    @Test
    void duplicateFlagIsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> parse("--name", "a", "--name", "b"));
        assertThrows(
                IllegalArgumentException.class, () -> parse("--force", "--force"));
    }

    @Test
    void missingOrEmptyValueIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> parse("--name"));
        assertThrows(IllegalArgumentException.class, () -> parse("--name="));
    }

    @Test
    void booleanFlagWithValueIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> parse("--force=yes"));
    }

    @Test
    void positionalArgumentIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> parse("plan"));
        assertThrows(IllegalArgumentException.class, () -> parse("--"));
        assertThrows(IllegalArgumentException.class, () -> parse("-name", "plan"));
    }

    @Test
    void requireNamesTheMissingFlag() {
        CliArgs args = parse("--name", "plan");
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> args.require("store"));
        assertTrue(e.getMessage().contains("--store"), e.getMessage());
        assertFalse(args.has("force"));
    }
}
