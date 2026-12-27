package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliDiffTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
        cli.run("init");
        cli.run("register", "--name", "txn_count_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "7");
        cli.run("register", "--name", "plan", "--type", "categorical",
                "--default", "free");
        cli.run("view", "--name", "churn", "--version", "1",
                "--features", "txn_count_7d,plan");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d",
                "--value", "12", "--at", "2026-12-03T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan",
                "--value", "free", "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan",
                "--value", "pro", "--at", "2026-12-11T00:00:00Z");
    }

    @Test
    void printsDiffForPinnedView() {
        CliTestSupport.Result result = cli.run("diff",
                "--entity", "user-42", "--view", "churn@v1",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-21T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":\"churn@v1\""), result.out());
        assertTrue(result.out().contains("\"changed_count\":2"), result.out());
        assertTrue(result.out().contains(
                "\"became_defaulted\":[\"txn_count_7d\"]"), result.out());
        assertTrue(result.out().contains("\"kind\":\"became_defaulted\""),
                result.out());
        assertTrue(result.out().contains("\"kind\":\"value_changed\""),
                result.out());
        assertTrue(result.out().contains("\"after_value\":\"pro\""), result.out());
    }

    @Test
    void failOnChangeGateExitsOneButStillPrints() {
        CliTestSupport.Result changed = cli.run("diff",
                "--entity", "user-42", "--features", "txn_count_7d,plan",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-21T00:00:00Z", "--fail-on-change");
        assertEquals(1, changed.exitCode(), changed.err());
        assertTrue(changed.out().contains("\"changed_count\":2"), changed.out());

        // Same instant twice: nothing changed, gate passes.
        CliTestSupport.Result same = cli.run("diff",
                "--entity", "user-42", "--features", "txn_count_7d,plan",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-06T00:00:00Z", "--fail-on-change");
        assertEquals(0, same.exitCode(), same.err());
        assertTrue(same.out().contains("\"unchanged\":true"), same.out());
    }

    @Test
    void unknownEntityStillDefaulted() {
        CliTestSupport.Result ghost = cli.run("diff",
                "--entity", "ghost", "--features", "plan",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-21T00:00:00Z");
        assertEquals(0, ghost.exitCode(), ghost.err());
        assertTrue(ghost.out().contains("\"kind\":\"still_defaulted\""),
                ghost.out());
    }

    @Test
    void refusalsExitTwo() {
        // Reversed instants are refused, not swapped.
        CliTestSupport.Result reversed = cli.run("diff",
                "--entity", "user-42", "--features", "plan",
                "--from", "2026-12-21T00:00:00Z",
                "--to", "2026-12-06T00:00:00Z");
        assertEquals(2, reversed.exitCode(), reversed.out());
        assertTrue(reversed.err().contains("from <= to"), reversed.err());
        // Both instants required — never a silent "now".
        assertEquals(2, cli.run("diff", "--entity", "user-42",
                "--features", "plan",
                "--from", "2026-12-06T00:00:00Z").exitCode());
        // Exactly one of --features / --view.
        assertEquals(2, cli.run("diff", "--entity", "user-42",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-21T00:00:00Z").exitCode());
        assertEquals(2, cli.run("diff", "--entity", "user-42",
                "--features", "plan", "--view", "churn@v1",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-21T00:00:00Z").exitCode());
        // Unknown feature / unpublished pin.
        assertEquals(2, cli.run("diff", "--entity", "user-42",
                "--features", "txn_count",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-21T00:00:00Z").exitCode());
        assertEquals(2, cli.run("diff", "--entity", "user-42",
                "--view", "churn@v9",
                "--from", "2026-12-06T00:00:00Z",
                "--to", "2026-12-21T00:00:00Z").exitCode());
    }
}
