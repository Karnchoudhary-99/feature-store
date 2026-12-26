package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliBatchScoreTest {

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
        cli.run("ingest", "--entity", "u1", "--feature", "txn_count_7d",
                "--value", "5", "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", "u1", "--feature", "plan",
                "--value", "pro", "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", "u2", "--feature", "plan",
                "--value", "team", "--at", "2026-12-01T00:00:00Z");
    }

    @Test
    void scoresInlineEntitiesAgainstPinnedView() {
        CliTestSupport.Result result = cli.run("batch-score",
                "--entities", "u1,u2,u3", "--view", "churn@v1",
                "--at", "2026-12-04T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":\"churn@v1\""), result.out());
        assertTrue(result.out().contains("\"entities\":3"), result.out());
        assertTrue(result.out().contains("\"fully_observed_rows\":1"),
                result.out());
        assertTrue(result.out().contains(
                "\"defaulted_counts\":{\"txn_count_7d\":2,\"plan\":1}"),
                result.out());
        assertTrue(result.out().contains(
                "\"entity_id\":\"u3\",\"features\":{\"txn_count_7d\":0.0,"
                        + "\"plan\":\"free\"},"
                        + "\"defaulted\":[\"txn_count_7d\",\"plan\"]"),
                result.out());
    }

    @Test
    void scoresEntitiesFileAgainstAdHocFeatures() throws IOException {
        Path entities = dir.resolve("cohort.txt");
        Files.writeString(entities, "# nightly cohort\nu1\n\nu2\n");
        CliTestSupport.Result result = cli.run("batch-score",
                "--entities-file", entities.toString(),
                "--features", "plan,txn_count_7d",
                "--at", "2026-12-04T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":null"), result.out());
        assertTrue(result.out().contains(
                "\"feature_names\":[\"plan\",\"txn_count_7d\"]"), result.out());
        assertTrue(result.out().contains("\"fully_observed_rows\":1"),
                result.out());
    }

    @Test
    void coverageGateExits1ButStillPrintsRows() {
        CliTestSupport.Result result = cli.run("batch-score",
                "--entities", "u1,u2", "--view", "churn@v1",
                "--at", "2026-12-04T00:00:00Z",
                "--min-fully-observed-rate", "0.9");
        assertEquals(1, result.exitCode(), result.out());
        assertTrue(result.out().contains("\"entity_id\":\"u2\""), result.out());
        // At exactly the observed rate the gate passes.
        assertEquals(0, cli.run("batch-score",
                "--entities", "u1,u2", "--view", "churn@v1",
                "--at", "2026-12-04T00:00:00Z",
                "--min-fully-observed-rate", "0.5").exitCode());
    }

    @Test
    void refusesAmbiguousOrBadInput() throws IOException {
        assertEquals(2, cli.run("batch-score",
                "--entities", "u1", "--entities-file", "x",
                "--view", "churn@v1").exitCode());
        assertEquals(2, cli.run("batch-score",
                "--entities", "u1",
                "--view", "churn@v1", "--features", "plan").exitCode());
        assertEquals(2, cli.run("batch-score",
                "--view", "churn@v1").exitCode());
        assertEquals(2, cli.run("batch-score",
                "--entities", "u1,u1", "--view", "churn@v1").exitCode());
        assertEquals(2, cli.run("batch-score",
                "--entities", "u1", "--view", "churn@v99").exitCode());
        assertEquals(2, cli.run("batch-score",
                "--entities", "u1", "--view", "churn@v1",
                "--min-fully-observed-rate", "1.5").exitCode());
        Path dupes = dir.resolve("dupes.txt");
        Files.writeString(dupes, "u1\nu1\n");
        CliTestSupport.Result dupe = cli.run("batch-score",
                "--entities-file", dupes.toString(), "--view", "churn@v1");
        assertEquals(2, dupe.exitCode());
        assertTrue(dupe.err().contains("line 2"), dupe.err());
    }
}
