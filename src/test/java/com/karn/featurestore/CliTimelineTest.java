package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliTimelineTest {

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
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d",
                "--value", "5", "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d",
                "--value", "9", "--at", "2026-12-11T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan",
                "--value", "pro", "--at", "2026-12-03T00:00:00Z");
    }

    @Test
    void printsFullTimelineWithStaleGap() {
        CliTestSupport.Result result = cli.run("timeline",
                "--entity", "user-42", "--feature", "txn_count_7d");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"entity_id\":\"user-42\""),
                result.out());
        assertTrue(result.out().contains("\"total_matching\":2"), result.out());
        assertTrue(result.out().contains("\"truncated\":false"), result.out());
        // Aged out Dec 8, refreshed Dec 11: a 3-day stale gap.
        assertTrue(result.out().contains(
                "\"total_stale_gap_seconds\":259200"), result.out());
        assertTrue(result.out().contains("\"value\":5"), result.out());
        assertTrue(result.out().contains("\"value\":9"), result.out());
        assertTrue(result.out().contains(
                "\"next_event_time\":\"2026-12-11T00:00:00Z\""), result.out());
    }

    @Test
    void windowAndLimitCompose() {
        CliTestSupport.Result windowed = cli.run("timeline",
                "--entity", "user-42", "--feature", "txn_count_7d",
                "--from", "2026-12-05T00:00:00Z",
                "--to", "2026-12-20T00:00:00Z");
        assertEquals(0, windowed.exitCode(), windowed.err());
        assertTrue(windowed.out().contains("\"total_matching\":1"),
                windowed.out());
        assertTrue(windowed.out().contains("\"value\":9"), windowed.out());

        CliTestSupport.Result limited = cli.run("timeline",
                "--entity", "user-42", "--feature", "txn_count_7d",
                "--limit", "1");
        assertEquals(0, limited.exitCode(), limited.err());
        assertTrue(limited.out().contains("\"total_matching\":2"),
                limited.out());
        assertTrue(limited.out().contains("\"returned\":1"), limited.out());
        assertTrue(limited.out().contains("\"truncated\":true"), limited.out());
    }

    @Test
    void unknownEntityEmptyUnknownFeatureRefused() {
        CliTestSupport.Result ghost = cli.run("timeline",
                "--entity", "ghost", "--feature", "plan");
        assertEquals(0, ghost.exitCode(), ghost.err());
        assertTrue(ghost.out().contains("\"entries\":[]"), ghost.out());

        CliTestSupport.Result typo = cli.run("timeline",
                "--entity", "user-42", "--feature", "txn_count");
        assertEquals(2, typo.exitCode());
        assertTrue(typo.err().contains("unknown feature"), typo.err());
    }

    @Test
    void badWindowAndLimitRefused() {
        CliTestSupport.Result badWindow = cli.run("timeline",
                "--entity", "user-42", "--feature", "plan",
                "--from", "2026-12-10T00:00:00Z",
                "--to", "2026-12-10T00:00:00Z");
        assertEquals(2, badWindow.exitCode());
        assertTrue(badWindow.err().contains("from < to"), badWindow.err());

        CliTestSupport.Result badLimit = cli.run("timeline",
                "--entity", "user-42", "--feature", "plan",
                "--limit", "0");
        assertEquals(2, badLimit.exitCode());

        CliTestSupport.Result missingFeature = cli.run("timeline",
                "--entity", "user-42");
        assertEquals(2, missingFeature.exitCode());
    }
}
