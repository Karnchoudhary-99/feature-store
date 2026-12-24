package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliFreshnessTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
        cli.run("init");
        cli.run("register", "--name", "plan", "--type", "categorical", "--default", "free");
        cli.run("register", "--name", "txn_count_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "7");
        cli.run("view", "--name", "churn", "--version", "1",
                "--features", "plan,txn_count_7d");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan", "--value", "pro",
                "--at", "2026-12-11T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d", "--value", "12",
                "--at", "2026-12-03T00:00:00Z");
        cli.run("ingest", "--entity", "user-7", "--feature", "plan", "--value", "free",
                "--at", "2026-12-11T00:00:00Z");
    }

    @Test
    void reportShowsFreshAndStaleBuckets() {
        CliTestSupport.Result result = cli.run("freshness", "--at", "2026-12-12T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"name\":\"plan\""), result.out());
        assertTrue(result.out().contains("\"fresh_rate\":1"), result.out());
        // user-42's txn count aged out; user-7 never had one.
        assertTrue(result.out().contains("\"stale\":1"), result.out());
        assertTrue(result.out().contains("\"missing\":1"), result.out());
        assertTrue(result.out().contains("\"healthy\":null"), result.out());
    }

    @Test
    void thresholdTurnsReportIntoCronAlert() {
        CliTestSupport.Result alert = cli.run("freshness",
                "--at", "2026-12-12T00:00:00Z", "--min-fresh-rate", "0.9");
        assertEquals(1, alert.exitCode(), alert.out());
        assertTrue(alert.out().contains("\"healthy\":false"), alert.out());
        assertTrue(alert.out().contains("\"alerts\":[\"txn_count_7d\"]"), alert.out());

        CliTestSupport.Result ok = cli.run("freshness",
                "--at", "2026-12-04T00:00:00Z", "--features", "txn_count_7d",
                "--min-fresh-rate", "0.4");
        assertEquals(0, ok.exitCode(), ok.out());
        assertTrue(ok.out().contains("\"healthy\":true"), ok.out());
    }

    @Test
    void viewScopeCoversExactlyThePinnedFeatures() {
        CliTestSupport.Result result = cli.run("freshness",
                "--at", "2026-12-12T00:00:00Z", "--view", "churn@v1");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"name\":\"plan\""), result.out());
        assertTrue(result.out().contains("\"name\":\"txn_count_7d\""), result.out());
    }

    @Test
    void badThresholdAndConflictingScopesAreUsageErrors() {
        assertEquals(2, cli.run("freshness", "--min-fresh-rate", "1.5").exitCode());
        assertEquals(2, cli.run("freshness", "--min-fresh-rate", "high").exitCode());
        assertEquals(2, cli.run("freshness",
                "--view", "churn@v1", "--features", "plan").exitCode());
        assertEquals(2, cli.run("freshness", "--view", "churn@v9").exitCode());
    }

    @Test
    void emptyStoreReadsZeroFreshNotHealthy() {
        CliTestSupport empty = new CliTestSupport(dir.resolve("empty.jsonl"));
        empty.run("init");
        empty.run("register", "--name", "plan", "--type", "categorical", "--default", "free");
        CliTestSupport.Result result = empty.run("freshness",
                "--at", "2026-12-12T00:00:00Z", "--min-fresh-rate", "0.9");
        assertEquals(1, result.exitCode(), result.out());
        assertTrue(result.out().contains("\"fresh_rate\":0"), result.out());
    }
}
