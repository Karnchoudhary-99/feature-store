package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliServeTest {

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
    }

    @Test
    void servePinnedViewNamesStaleEntryAsDefaulted() {
        // txn_count_7d is 9 days old at serve time, past its 7-day TTL.
        CliTestSupport.Result result = cli.run("serve",
                "--entity", "user-42", "--view", "churn@v1",
                "--at", "2026-12-12T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":\"churn@v1\""), result.out());
        assertTrue(result.out().contains("\"plan\":\"pro\""), result.out());
        assertTrue(result.out().contains("\"txn_count_7d\":0"), result.out());
        assertTrue(result.out().contains("\"defaulted\":[\"txn_count_7d\"]"), result.out());
    }

    @Test
    void servePointInTimeNeverSeesTheFuture() {
        CliTestSupport.Result result = cli.run("serve",
                "--entity", "user-42", "--features", "plan,txn_count_7d",
                "--at", "2026-12-05T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        // plan only becomes pro on Dec 11; on Dec 5 it is missing.
        assertTrue(result.out().contains("\"plan\":\"free\""), result.out());
        assertTrue(result.out().contains("\"txn_count_7d\":12"), result.out());
        assertTrue(result.out().contains("\"defaulted\":[\"plan\"]"), result.out());
        assertTrue(result.out().contains("\"view\":null"), result.out());
    }

    @Test
    void unknownEntityDefaultsVisiblyInsteadOfErroring() {
        CliTestSupport.Result result = cli.run("serve",
                "--entity", "ghost", "--view", "churn@v1",
                "--at", "2026-12-12T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"defaulted\":[\"plan\",\"txn_count_7d\"]"),
                result.out());
    }

    @Test
    void serveNeedsExactlyOneOfFeaturesOrView() {
        assertEquals(2, cli.run("serve", "--entity", "user-42").exitCode());
        assertEquals(2, cli.run("serve",
                "--entity", "user-42", "--features", "plan", "--view", "churn@v1").exitCode());
    }

    @Test
    void badPinAndUnpublishedVersionAreErrors() {
        CliTestSupport.Result badPin = cli.run("serve",
                "--entity", "user-42", "--view", "churn-1");
        assertEquals(2, badPin.exitCode());
        assertTrue(badPin.err().contains("churn@v1"), badPin.err());

        CliTestSupport.Result unpublished = cli.run("serve",
                "--entity", "user-42", "--view", "churn@v9");
        assertEquals(2, unpublished.exitCode());
        assertTrue(unpublished.err().contains("published versions"), unpublished.err());
    }

    @Test
    void unknownFeatureInListIsAnError() {
        assertEquals(2, cli.run("serve",
                "--entity", "user-42", "--features", "plan,ghost").exitCode());
    }
}
