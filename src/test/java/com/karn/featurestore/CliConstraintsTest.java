package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliConstraintsTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
        assertEquals(0, cli.run("init").exitCode());
    }

    @Test
    void registerWithRangeAndAllowedDomains() {
        CliTestSupport.Result score = cli.run("register",
                "--name", "score", "--type", "numeric", "--default", "0",
                "--min", "0", "--max", "1");
        assertEquals(0, score.exitCode(), score.err());
        assertTrue(score.out().contains("\"constraints\":{\"min\":0,\"max\":1}"), score.out());

        CliTestSupport.Result plan = cli.run("register",
                "--name", "plan", "--type", "categorical", "--default", "free",
                "--allowed", "free,pro,team");
        assertEquals(0, plan.exitCode(), plan.err());
        assertTrue(plan.out().contains("\"allowed\":[\"free\",\"pro\",\"team\"]"), plan.out());

        CliTestSupport.Result plain = cli.run("register",
                "--name", "spend_7d", "--type", "numeric", "--default", "0");
        assertTrue(plain.out().contains("\"constraints\":null"), plain.out());

        CliTestSupport.Result features = cli.run("features");
        assertEquals(0, features.exitCode(), features.err());
        assertTrue(features.out().contains("\"min\":0"), features.out());
        assertTrue(features.out().contains("\"allowed\":[\"free\",\"pro\",\"team\"]"),
                features.out());
    }

    @Test
    void outOfDomainIngestIsRefusedFromTheShell() {
        cli.run("register", "--name", "score", "--type", "numeric",
                "--default", "0", "--min", "0", "--max", "1");
        CliTestSupport.Result bad = cli.run("ingest",
                "--entity", "u1", "--feature", "score", "--value", "7.5",
                "--at", "2026-12-01T00:00:00Z");
        assertEquals(2, bad.exitCode());
        assertTrue(bad.err().contains("declared maximum"), bad.err());

        CliTestSupport.Result good = cli.run("ingest",
                "--entity", "u1", "--feature", "score", "--value", "0.5",
                "--at", "2026-12-01T00:00:00Z");
        assertEquals(0, good.exitCode(), good.err());
    }

    @Test
    void invalidConstraintFlagsAreUsageErrors() {
        // Both kinds at once.
        assertEquals(2, cli.run("register", "--name", "score", "--type", "numeric",
                "--default", "0", "--min", "0", "--allowed", "a,b").exitCode());
        // Range on a categorical feature.
        assertEquals(2, cli.run("register", "--name", "plan", "--type", "categorical",
                "--default", "free", "--min", "0").exitCode());
        // Allowed set on a numeric feature.
        assertEquals(2, cli.run("register", "--name", "score", "--type", "numeric",
                "--default", "0", "--allowed", "a,b").exitCode());
        // Non-numeric bound.
        CliTestSupport.Result bound = cli.run("register", "--name", "score",
                "--type", "numeric", "--default", "0", "--min", "low");
        assertEquals(2, bound.exitCode());
        assertTrue(bound.err().contains("--min must be a finite number"), bound.err());
        // Default outside its own domain.
        assertEquals(2, cli.run("register", "--name", "score", "--type", "numeric",
                "--default", "5", "--max", "1").exitCode());
        // Inverted range.
        assertEquals(2, cli.run("register", "--name", "score", "--type", "numeric",
                "--default", "0", "--min", "2", "--max", "1").exitCode());
    }
}
