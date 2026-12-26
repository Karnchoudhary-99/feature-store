package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliExpiryTest {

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
    void forecastsWholeStoreWithExpiringEntry() {
        CliTestSupport.Result result = cli.run("expiry",
                "--within-days", "5", "--at", "2026-12-07T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"total_expiring\":1"), result.out());
        assertTrue(result.out().contains("\"at_risk\":[\"txn_count_7d\"]"),
                result.out());
        assertTrue(result.out().contains("\"entity_id\":\"user-42\""),
                result.out());
        assertTrue(result.out().contains(
                "\"expires_at\":\"2026-12-10T00:00:00Z\""), result.out());
        assertTrue(result.out().contains("\"name\":\"plan\""), result.out());
        assertTrue(result.out().contains("\"never_expires\":1"), result.out());
    }

    @Test
    void scopesToPinnedViewAndAdHocFeatures() {
        CliTestSupport.Result pinned = cli.run("expiry",
                "--within-hours", "120", "--view", "churn@v1",
                "--at", "2026-12-07T00:00:00Z");
        assertEquals(0, pinned.exitCode(), pinned.err());
        assertTrue(pinned.out().contains("\"view\":\"churn@v1\""), pinned.out());
        assertTrue(pinned.out().contains("\"horizon_seconds\":432000"),
                pinned.out());

        CliTestSupport.Result adHoc = cli.run("expiry",
                "--within-minutes", "60", "--features", "plan",
                "--at", "2026-12-07T00:00:00Z");
        assertEquals(0, adHoc.exitCode(), adHoc.err());
        assertTrue(adHoc.out().contains("\"total_expiring\":0"), adHoc.out());
        assertTrue(adHoc.out().contains("\"earliest_expiry\":null"), adHoc.out());
    }

    @Test
    void projectedRateGateExits1ButStillPrints() {
        CliTestSupport.Result gated = cli.run("expiry",
                "--within-days", "5", "--at", "2026-12-07T00:00:00Z",
                "--min-projected-fresh-rate", "0.9");
        assertEquals(1, gated.exitCode(), gated.out());
        assertTrue(gated.out().contains("\"projected_fresh\":0"), gated.out());

        CliTestSupport.Result passing = cli.run("expiry",
                "--within-days", "5", "--features", "plan",
                "--at", "2026-12-07T00:00:00Z",
                "--min-projected-fresh-rate", "0.9");
        assertEquals(0, passing.exitCode(), passing.err());
    }

    @Test
    void horizonIsRequiredExactlyOnceAndPositive() {
        CliTestSupport.Result missing = cli.run("expiry",
                "--at", "2026-12-07T00:00:00Z");
        assertEquals(2, missing.exitCode());
        assertTrue(missing.err().contains("--within-days"), missing.err());

        CliTestSupport.Result twice = cli.run("expiry",
                "--within-days", "5", "--within-hours", "5");
        assertEquals(2, twice.exitCode());
        assertTrue(twice.err().contains("exactly one"), twice.err());

        CliTestSupport.Result zero = cli.run("expiry", "--within-days", "0");
        assertEquals(2, zero.exitCode());
        assertTrue(zero.err().contains("must be positive"), zero.err());

        CliTestSupport.Result badRate = cli.run("expiry",
                "--within-days", "5", "--min-projected-fresh-rate", "2");
        assertEquals(2, badRate.exitCode());
        assertTrue(badRate.err().contains("between 0 and 1"), badRate.err());
    }
}
