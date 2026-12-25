package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Deprecation from the shell: retire with a reason and a
 * replacement, watch ingestion and new view versions refuse it
 * while the pinned view keeps serving, then reactivate. The
 * retirement instant is required — never silently "now".
 */
class CliDeprecationTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
        cli.run("init");
        cli.run("register", "--name", "plan", "--type", "categorical", "--default", "free");
        cli.run("register", "--name", "txn_count_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "30");
        cli.run("register", "--name", "txn_count_28d", "--type", "numeric",
                "--default", "0");
        cli.run("view", "--name", "churn", "--version", "1",
                "--features", "plan,txn_count_7d");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d",
                "--value", "7", "--at", "2026-12-01T00:00:00Z");
    }

    private CliTestSupport.Result deprecate() {
        return cli.run("deprecate", "--feature", "txn_count_7d",
                "--reason", "superseded by the 28-day window",
                "--replacement", "txn_count_28d",
                "--at", "2026-12-20T00:00:00Z");
    }

    @Test
    void deprecateReportsAndFeaturesListShowsIt() {
        CliTestSupport.Result result = deprecate();
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"feature\":\"txn_count_7d\""), result.out());
        assertTrue(result.out().contains("\"replacement\":\"txn_count_28d\""), result.out());
        assertTrue(result.out().contains("\"deprecated_at\":\"2026-12-20T00:00:00Z\""),
                result.out());

        CliTestSupport.Result features = cli.run("features");
        assertEquals(0, features.exitCode(), features.err());
        assertTrue(features.out().contains("\"deprecated\":true"), features.out());
        assertTrue(features.out().contains(
                "\"reason\":\"superseded by the 28-day window\""), features.out());
        assertTrue(features.out().contains("\"deprecated\":false"), features.out());
    }

    @Test
    void ingestAndNewViewRefuseButPinnedViewServes() {
        deprecate();
        CliTestSupport.Result ingest = cli.run("ingest", "--entity", "user-42",
                "--feature", "txn_count_7d", "--value", "9",
                "--at", "2026-12-20T00:00:00Z");
        assertEquals(2, ingest.exitCode());
        assertTrue(ingest.err().contains("is deprecated"), ingest.err());

        CliTestSupport.Result view = cli.run("view", "--name", "churn",
                "--version", "2", "--features", "plan,txn_count_7d");
        assertEquals(2, view.exitCode());
        assertTrue(view.err().contains("names deprecated feature"), view.err());

        CliTestSupport.Result served = cli.run("serve", "--entity", "user-42",
                "--view", "churn@v1", "--at", "2026-12-20T00:00:00Z");
        assertEquals(0, served.exitCode(), served.err());
        assertTrue(served.out().contains("\"txn_count_7d\":7"), served.out());
    }

    @Test
    void deprecatedCommandIsTheRetirementChecklist() {
        CliTestSupport.Result empty = cli.run("deprecated");
        assertEquals(0, empty.exitCode(), empty.err());
        assertEquals("{\"deprecated\":[]}", empty.out().strip());

        deprecate();
        CliTestSupport.Result checklist = cli.run("deprecated");
        assertEquals(0, checklist.exitCode(), checklist.err());
        assertTrue(checklist.out().contains("\"still_in_use\":true"), checklist.out());
        assertTrue(checklist.out().contains("\"id\":\"churn@v1\""), checklist.out());
        assertTrue(checklist.out().contains("\"replacement\":\"txn_count_28d\""),
                checklist.out());
    }

    @Test
    void reactivateRestoresIngestion() {
        deprecate();
        CliTestSupport.Result result = cli.run(
                "reactivate", "--feature", "txn_count_7d");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"reactivated\":\"txn_count_7d\""), result.out());

        CliTestSupport.Result ingest = cli.run("ingest", "--entity", "user-42",
                "--feature", "txn_count_7d", "--value", "9",
                "--at", "2026-12-20T00:00:00Z");
        assertEquals(0, ingest.exitCode(), ingest.err());
    }

    @Test
    void errorsExit2AndChangeNothing() {
        // Missing --at: the retirement instant is never invented.
        CliTestSupport.Result noAt = cli.run("deprecate", "--feature", "txn_count_7d",
                "--reason", "why");
        assertEquals(2, noAt.exitCode());

        // Unknown replacement.
        CliTestSupport.Result badReplacement = cli.run("deprecate",
                "--feature", "txn_count_7d", "--reason", "why",
                "--replacement", "nope", "--at", "2026-12-20T00:00:00Z");
        assertEquals(2, badReplacement.exitCode());
        assertTrue(badReplacement.err().contains("is not registered"),
                badReplacement.err());

        // Reactivating an active feature.
        CliTestSupport.Result reactivate = cli.run(
                "reactivate", "--feature", "txn_count_7d");
        assertEquals(2, reactivate.exitCode());
        assertTrue(reactivate.err().contains("not deprecated"), reactivate.err());

        // None of the failures retired anything.
        CliTestSupport.Result features = cli.run("features");
        assertTrue(!features.out().contains("\"deprecated\":true"), features.out());
    }
}
