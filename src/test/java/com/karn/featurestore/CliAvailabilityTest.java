package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliAvailabilityTest {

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
                "--value", "pro", "--at", "2026-12-03T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d",
                "--value", "12", "--at", "2026-12-03T00:00:00Z");
    }

    @Test
    void reportsWholeStoreOverWindow() {
        CliTestSupport.Result result = cli.run("availability",
                "--from", "2026-12-01T00:00:00Z",
                "--to", "2026-12-15T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"window_seconds\":1209600"),
                result.out());
        assertTrue(result.out().contains("\"total_gaps\":3"), result.out());
        assertTrue(result.out().contains(
                "\"gapped\":[\"txn_count_7d\",\"plan\"]"), result.out());
        assertTrue(result.out().contains("\"entity_id\":\"user-42\""),
                result.out());
        // txn: missing 2d, fresh 7d, stale 5d of the 14-day window.
        assertTrue(result.out().contains("\"availability_rate\":0.5"),
                result.out());
        assertTrue(result.out().contains("\"stale_seconds\":432000"),
                result.out());
    }

    @Test
    void scopesToPinnedViewAndAdHocFeatures() {
        CliTestSupport.Result pinned = cli.run("availability",
                "--from", "2026-12-03T00:00:00Z",
                "--to", "2026-12-10T00:00:00Z",
                "--view", "churn@v1");
        assertEquals(0, pinned.exitCode(), pinned.err());
        assertTrue(pinned.out().contains("\"view\":\"churn@v1\""), pinned.out());
        assertTrue(pinned.out().contains("\"fully_available\":true"),
                pinned.out());
        assertTrue(pinned.out().contains("\"total_gaps\":0"), pinned.out());

        CliTestSupport.Result adHoc = cli.run("availability",
                "--from", "2026-12-03T00:00:00Z",
                "--to", "2026-12-17T00:00:00Z",
                "--features", "plan");
        assertEquals(0, adHoc.exitCode(), adHoc.err());
        assertTrue(adHoc.out().contains("\"view\":null"), adHoc.out());
        assertTrue(adHoc.out().contains("\"availability_rate\":1"),
                adHoc.out());
    }

    @Test
    void availabilityGateExits1ButStillPrints() {
        CliTestSupport.Result gated = cli.run("availability",
                "--from", "2026-12-01T00:00:00Z",
                "--to", "2026-12-15T00:00:00Z",
                "--min-availability-rate", "0.9");
        assertEquals(1, gated.exitCode(), gated.out());
        assertTrue(gated.out().contains("\"total_gaps\":3"), gated.out());

        CliTestSupport.Result passing = cli.run("availability",
                "--from", "2026-12-03T00:00:00Z",
                "--to", "2026-12-10T00:00:00Z",
                "--min-availability-rate", "0.9");
        assertEquals(0, passing.exitCode(), passing.err());
    }

    @Test
    void refusesMissingOrBadWindow() {
        CliTestSupport.Result noFrom = cli.run("availability",
                "--to", "2026-12-15T00:00:00Z");
        assertEquals(2, noFrom.exitCode(), noFrom.out());

        CliTestSupport.Result backwards = cli.run("availability",
                "--from", "2026-12-15T00:00:00Z",
                "--to", "2026-12-01T00:00:00Z");
        assertEquals(2, backwards.exitCode(), backwards.out());

        CliTestSupport.Result bothScopes = cli.run("availability",
                "--from", "2026-12-01T00:00:00Z",
                "--to", "2026-12-15T00:00:00Z",
                "--view", "churn@v1", "--features", "plan");
        assertEquals(2, bothScopes.exitCode(), bothScopes.out());

        CliTestSupport.Result badRate = cli.run("availability",
                "--from", "2026-12-01T00:00:00Z",
                "--to", "2026-12-15T00:00:00Z",
                "--min-availability-rate", "1.5");
        assertEquals(2, badRate.exitCode(), badRate.out());
    }
}
