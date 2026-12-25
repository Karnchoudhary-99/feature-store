package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliLineageTest {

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
        cli.run("register", "--name", "spend_7d", "--type", "numeric", "--default", "0");
        cli.run("view", "--name", "churn", "--version", "1", "--features", "plan");
        cli.run("view", "--name", "churn", "--version", "2",
                "--features", "plan,txn_count_7d");
    }

    @Test
    void lineageNamesDirectAndAffectedViews() {
        CliTestSupport.Result result = cli.run("lineage", "--feature", "txn_count_7d");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"feature\":\"txn_count_7d\""), result.out());
        assertTrue(result.out().contains("\"derived\":false"), result.out());
        assertTrue(result.out().contains("\"depth\":0"), result.out());
        assertTrue(result.out().contains("\"id\":\"churn@v2\""), result.out());
        assertTrue(result.out().contains("\"via_features\":[\"txn_count_7d\"]"),
                result.out());
        // A snapshot holds no derived features, so nothing reads it here.
        assertTrue(result.out().contains("\"transitive_dependents\":[]"), result.out());
    }

    @Test
    void unusedFeatureLineageIsEmptyButSuccessful() {
        CliTestSupport.Result result = cli.run("lineage", "--feature", "spend_7d");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"direct_views\":[]"), result.out());
        assertTrue(result.out().contains("\"affected_views\":[]"), result.out());
    }

    @Test
    void unknownFeatureExits2InsteadOfPrintingEmptyLineage() {
        CliTestSupport.Result result = cli.run("lineage", "--feature", "nope");
        assertEquals(2, result.exitCode(), result.out());
        assertTrue(result.err().contains("unknown feature 'nope'"), result.err());
    }

    @Test
    void missingFeatureFlagIsUsageError() {
        CliTestSupport.Result result = cli.run("lineage");
        assertEquals(2, result.exitCode(), result.out());
    }
}
