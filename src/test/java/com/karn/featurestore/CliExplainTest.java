package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliExplainTest {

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
                "--features", "plan,txn_count_7d");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan",
                "--value", "pro", "--at", "2026-12-11T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d",
                "--value", "12", "--at", "2026-12-03T00:00:00Z");
    }

    @Test
    void explainsPinnedViewWithPerEntryCauses() {
        CliTestSupport.Result result = cli.run("explain",
                "--entity", "user-42", "--view", "churn@v1",
                "--at", "2026-12-21T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":\"churn@v1\""), result.out());
        assertTrue(result.out().contains("\"observed_count\":1"), result.out());
        assertTrue(result.out().contains("\"defaulted\":[\"txn_count_7d\"]"),
                result.out());
        assertTrue(result.out().contains(
                "\"feature\":\"txn_count_7d\",\"status\":\"stale\""),
                result.out());
        assertTrue(result.out().contains(
                "\"expires_at\":\"2026-12-10T00:00:00Z\""), result.out());
        assertTrue(result.out().contains(
                "\"feature\":\"plan\",\"status\":\"fresh\",\"value\":\"pro\""),
                result.out());
    }

    @Test
    void explainsAdHocFeaturesPointInTime() {
        CliTestSupport.Result result = cli.run("explain",
                "--entity", "user-42", "--features", "txn_count_7d,plan",
                "--at", "2026-12-06T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":null"), result.out());
        // On Dec 6 the Dec 11 plan upgrade is still in the future:
        // missing, with the future event named but never its value.
        assertTrue(result.out().contains(
                "\"feature\":\"plan\",\"status\":\"missing\""), result.out());
        assertTrue(result.out().contains(
                "\"next_event_time\":\"2026-12-11T00:00:00Z\""), result.out());
        assertTrue(result.out().contains(
                "\"feature\":\"txn_count_7d\",\"status\":\"fresh\""),
                result.out());
    }

    @Test
    void requireFullyObservedExits1ButStillPrintsTheExplanation() {
        CliTestSupport.Result gated = cli.run("explain",
                "--entity", "user-42", "--view", "churn@v1",
                "--at", "2026-12-21T00:00:00Z", "--require-fully-observed");
        assertEquals(1, gated.exitCode(), gated.out());
        assertTrue(gated.out().contains("\"status\":\"stale\""), gated.out());

        CliTestSupport.Result observed = cli.run("explain",
                "--entity", "user-42", "--features", "plan",
                "--at", "2026-12-21T00:00:00Z", "--require-fully-observed");
        assertEquals(0, observed.exitCode(), observed.err());
        assertTrue(observed.out().contains("\"fully_observed\":true"),
                observed.out());
    }

    @Test
    void unknownEntityExplainsAsMissingNotAnError() {
        CliTestSupport.Result result = cli.run("explain",
                "--entity", "ghost", "--view", "churn@v1",
                "--at", "2026-12-21T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"observed_count\":0"), result.out());
    }

    @Test
    void badRequestsExit2() {
        assertEquals(2, cli.run("explain", "--entity", "user-42",
                "--at", "2026-12-21T00:00:00Z").exitCode());
        assertEquals(2, cli.run("explain", "--entity", "user-42",
                "--features", "plan", "--view", "churn@v1").exitCode());
        assertEquals(2, cli.run("explain", "--entity", "user-42",
                "--features", "plna").exitCode());
        assertEquals(2, cli.run("explain", "--entity", "user-42",
                "--view", "churn@v9").exitCode());
        assertEquals(2, cli.run("explain", "--view", "churn@v1").exitCode());
    }

    @Test
    void helpNamesTheCommand() {
        CliTestSupport.Result help = CliTestSupport.runRaw("help");
        assertEquals(0, help.exitCode());
        assertTrue(help.out().contains("explain"), help.out());
        assertTrue(help.out().contains("--require-fully-observed"), help.out());
    }
}
