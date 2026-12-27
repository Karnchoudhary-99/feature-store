package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliCohortTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
        cli.run("init");
        cli.run("register", "--name", "spend_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "7");
        cli.run("register", "--name", "plan", "--type", "categorical",
                "--default", "free");
        // u1/u2 fresh pro spenders, u3 small spender, u4 known only
        // by plan (spend defaulted — must never match on the default).
        ingest("u1", "50", "pro");
        ingest("u2", "80", "pro");
        ingest("u3", "10", "pro");
        cli.run("ingest", "--entity", "u4", "--feature", "plan",
                "--value", "pro", "--at", "2026-12-01T00:00:00Z");
    }

    private void ingest(String entity, String spend, String plan) {
        cli.run("ingest", "--entity", entity, "--feature", "spend_7d",
                "--value", spend, "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", entity, "--feature", "plan",
                "--value", plan, "--at", "2026-12-01T00:00:00Z");
    }

    @Test
    void whereClausesFindTheCohortAndCountExcluded() {
        CliTestSupport.Result result = cli.run("cohort",
                "--where", "spend_7d:gte:30;plan:eq:pro",
                "--at", "2026-12-02T00:00:00Z");

        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"entity_ids\":[\"u1\",\"u2\"]"),
                result.out());
        assertTrue(result.out().contains("\"total_matches\":2"), result.out());
        assertTrue(result.out().contains("\"excluded_entities\":1"),
                result.out());
    }

    @Test
    void limitStatesTruncation() {
        CliTestSupport.Result result = cli.run("cohort",
                "--where", "spend_7d:gte:30",
                "--at", "2026-12-02T00:00:00Z", "--limit", "1");

        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"entity_ids\":[\"u1\"]"),
                result.out());
        assertTrue(result.out().contains("\"total_matches\":2"), result.out());
        assertTrue(result.out().contains("\"truncated\":true"), result.out());
    }

    @Test
    void failIfEmptyGateExitsOneButStillPrints() {
        CliTestSupport.Result gated = cli.run("cohort",
                "--where", "spend_7d:gt:1000",
                "--at", "2026-12-02T00:00:00Z", "--fail-if-empty");
        assertEquals(1, gated.exitCode(), gated.err());
        assertTrue(gated.out().contains("\"total_matches\":0"), gated.out());

        CliTestSupport.Result passing = cli.run("cohort",
                "--where", "spend_7d:gte:30",
                "--at", "2026-12-02T00:00:00Z", "--fail-if-empty");
        assertEquals(0, passing.exitCode(), passing.err());
    }

    @Test
    void badWhereIsAUsageError() {
        CliTestSupport.Result unknown = cli.run("cohort",
                "--where", "nope:eq:1", "--at", "2026-12-02T00:00:00Z");
        assertEquals(2, unknown.exitCode());
        assertTrue(unknown.err().contains("unknown feature 'nope'"),
                unknown.err());

        CliTestSupport.Result missing = cli.run("cohort",
                "--at", "2026-12-02T00:00:00Z");
        assertEquals(2, missing.exitCode());
        assertTrue(missing.err().contains("--where"), missing.err());

        CliTestSupport.Result badLimit = cli.run("cohort",
                "--where", "spend_7d:gte:30",
                "--at", "2026-12-02T00:00:00Z", "--limit", "0");
        assertEquals(2, badLimit.exitCode());
    }
}
