package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliCorrelationTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
        cli.run("init");
        cli.run("register", "--name", "txn_count_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "30");
        cli.run("register", "--name", "spend_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "30");
        cli.run("register", "--name", "plan", "--type", "categorical",
                "--default", "free");
        cli.run("view", "--name", "churn", "--version", "1",
                "--features", "plan,txn_count_7d,spend_7d");
        for (int i = 1; i <= 4; i++) {
            cli.run("ingest", "--entity", "u" + i, "--feature", "txn_count_7d",
                    "--value", Integer.toString(i),
                    "--at", "2026-12-01T00:00:00Z");
            cli.run("ingest", "--entity", "u" + i, "--feature", "spend_7d",
                    "--value", Integer.toString(i * 10),
                    "--at", "2026-12-01T00:00:00Z");
        }
    }

    @Test
    void wholeStoreReportNamesSkippedPlan() {
        CliTestSupport.Result result = cli.run("correlation",
                "--at", "2026-12-02T00:00:00Z");

        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"skipped_features\":[\"plan\"]"),
                result.out());
        assertTrue(result.out().contains("\"pearson\":1"), result.out());
        assertTrue(result.out().contains("\"paired_entities\":4"),
                result.out());
    }

    @Test
    void pairModePrintsStandalonePair() {
        CliTestSupport.Result result = cli.run("correlation",
                "--pair", "txn_count_7d,spend_7d",
                "--at", "2026-12-02T00:00:00Z");

        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"feature_a\":\"txn_count_7d\""),
                result.out());
        assertTrue(result.out().contains("\"strength\":\"very_strong\""),
                result.out());
    }

    @Test
    void viewScopeNamesThePin() {
        CliTestSupport.Result result = cli.run("correlation",
                "--view", "churn@v1", "--at", "2026-12-02T00:00:00Z");

        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":\"churn@v1\""),
                result.out());
    }

    @Test
    void redundancyGateExitsOneButStillPrints() {
        CliTestSupport.Result gated = cli.run("correlation",
                "--at", "2026-12-02T00:00:00Z",
                "--max-abs-pearson", "0.9");
        assertEquals(1, gated.exitCode(), gated.err());
        assertTrue(gated.out().contains("\"pearson\":1"), gated.out());

        // A threshold above every coefficient passes.
        CliTestSupport.Result pairGated = cli.run("correlation",
                "--pair", "txn_count_7d,spend_7d",
                "--at", "2026-12-02T00:00:00Z",
                "--max-abs-pearson", "0.9");
        assertEquals(1, pairGated.exitCode(), pairGated.err());
    }

    @Test
    void undefinedPairDoesNotTripTheGate() {
        // Judged long after the TTL: nobody pairs, the coefficient
        // is undefined, and undefined is not redundancy.
        CliTestSupport.Result result = cli.run("correlation",
                "--pair", "txn_count_7d,spend_7d",
                "--at", "2027-02-01T00:00:00Z",
                "--max-abs-pearson", "0.9");

        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"status\":\"insufficient_data\""),
                result.out());
        assertTrue(result.out().contains("\"pearson\":null"), result.out());
    }

    @Test
    void badScopesAndThresholdsAreUsageErrors() {
        assertEquals(2, cli.run("correlation",
                "--pair", "txn_count_7d",
                "--at", "2026-12-02T00:00:00Z").exitCode());
        assertEquals(2, cli.run("correlation",
                "--pair", "txn_count_7d,plan",
                "--at", "2026-12-02T00:00:00Z").exitCode());
        assertEquals(2, cli.run("correlation",
                "--pair", "txn_count_7d,spend_7d",
                "--view", "churn@v1",
                "--at", "2026-12-02T00:00:00Z").exitCode());
        assertEquals(2, cli.run("correlation",
                "--at", "2026-12-02T00:00:00Z",
                "--max-abs-pearson", "0").exitCode());
        assertEquals(2, cli.run("correlation",
                "--at", "2026-12-02T00:00:00Z",
                "--max-abs-pearson", "banana").exitCode());
        assertEquals(2, cli.run("correlation",
                "--view", "churn@v99",
                "--at", "2026-12-02T00:00:00Z").exitCode());
    }
}
