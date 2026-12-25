package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliDistributionDriftTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
        cli.run("init");
        cli.run("register", "--name", "plan", "--type", "categorical", "--default", "free");
        cli.run("register", "--name", "txn_count_7d", "--type", "numeric", "--default", "0");
        cli.run("view", "--name", "churn", "--version", "1",
                "--features", "plan,txn_count_7d");
        // Baseline half of December: everyone free, small txn counts.
        for (String entity : new String[] {"user-1", "user-2", "user-3", "user-4"}) {
            cli.run("ingest", "--entity", entity, "--feature", "plan", "--value", "free",
                    "--at", "2026-12-02T00:00:00Z");
            cli.run("ingest", "--entity", entity, "--feature", "txn_count_7d", "--value", "2",
                    "--at", "2026-12-02T00:00:00Z");
        }
        // Current half: everyone pro, large txn counts.
        for (String entity : new String[] {"user-1", "user-2", "user-3", "user-4"}) {
            cli.run("ingest", "--entity", entity, "--feature", "plan", "--value", "pro",
                    "--at", "2026-12-20T00:00:00Z");
            cli.run("ingest", "--entity", entity, "--feature", "txn_count_7d", "--value", "40",
                    "--at", "2026-12-20T00:00:00Z");
        }
    }

    private CliTestSupport.Result drift(String... extra) {
        String[] base = {"--baseline-from", "2026-12-01T00:00:00Z",
                "--baseline-to", "2026-12-15T00:00:00Z",
                "--current-from", "2026-12-15T00:00:00Z",
                "--current-to", "2027-01-01T00:00:00Z"};
        String[] args = new String[base.length + extra.length];
        System.arraycopy(base, 0, args, 0, base.length);
        System.arraycopy(extra, 0, args, base.length, extra.length);
        return cli.run("drift", args);
    }

    @Test
    void distributionReportsWindowStatsAndCategories() {
        CliTestSupport.Result result = cli.run("distribution",
                "--from", "2026-12-01T00:00:00Z", "--to", "2026-12-15T00:00:00Z",
                "--view", "churn@v1");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"view\":\"churn@v1\""), result.out());
        assertTrue(result.out().contains("\"empty_features\":[]"), result.out());
        assertTrue(result.out().contains("\"observations\":4"), result.out());
        assertTrue(result.out().contains("\"free\":{\"count\":4,\"share\":1}"), result.out());
        assertTrue(result.out().contains("\"mean\":2"), result.out());
    }

    @Test
    void distributionNamesEmptyFeaturesAndNeedsBothBounds() {
        CliTestSupport.Result empty = cli.run("distribution",
                "--from", "2027-02-01T00:00:00Z", "--to", "2027-03-01T00:00:00Z");
        assertEquals(0, empty.exitCode(), empty.err());
        assertTrue(empty.out().contains(
                "\"empty_features\":[\"plan\",\"txn_count_7d\"]"), empty.out());
        assertTrue(empty.out().contains("\"numeric\":null"), empty.out());
        assertEquals(2, cli.run("distribution",
                "--from", "2026-12-01T00:00:00Z").exitCode());
        assertEquals(2, cli.run("distribution",
                "--from", "2026-12-15T00:00:00Z",
                "--to", "2026-12-01T00:00:00Z").exitCode());
        assertEquals(2, cli.run("distribution",
                "--from", "2026-12-01T00:00:00Z", "--to", "2026-12-15T00:00:00Z",
                "--view", "churn@v1", "--features", "plan").exitCode());
    }

    @Test
    void driftReportsSignificantShiftWithNestedDistributions() {
        CliTestSupport.Result result = drift("--view", "churn@v1");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"status\":\"significant\""), result.out());
        assertTrue(result.out().contains("\"drifted\":[\"plan\",\"txn_count_7d\"]")
                || result.out().contains("\"drifted\":[\"txn_count_7d\",\"plan\"]"),
                result.out());
        assertTrue(result.out().contains("\"insufficient_data\":[]"), result.out());
        assertTrue(result.out().contains("\"new_categories\":[\"pro\"]"), result.out());
        assertTrue(result.out().contains("\"disappeared_categories\":[\"free\"]"),
                result.out());
        assertTrue(result.out().contains("\"mean_shift\":38"), result.out());
        assertTrue(result.out().contains("\"healthy\":null"), result.out());
        assertTrue(result.out().contains("\"alerts\":[]"), result.out());
    }

    @Test
    void minPsiExitsOneForCronWhenFeaturesAlert() {
        CliTestSupport.Result result = drift("--min-psi", "0.25");
        assertEquals(1, result.exitCode(), result.out());
        assertTrue(result.out().contains("\"healthy\":false"), result.out());
        assertTrue(result.out().contains("\"alerts\":["), result.out());
        assertTrue(result.out().contains("\"plan\""), result.out());
    }

    @Test
    void identicalWindowsAreStableAndHealthy() {
        CliTestSupport.Result result = cli.run("drift",
                "--baseline-from", "2026-12-01T00:00:00Z",
                "--baseline-to", "2026-12-15T00:00:00Z",
                "--current-from", "2026-12-01T00:00:00Z",
                "--current-to", "2026-12-15T00:00:00Z",
                "--min-psi", "0.25");
        assertEquals(0, result.exitCode(), result.out());
        assertTrue(result.out().contains("\"status\":\"stable\""), result.out());
        assertTrue(result.out().contains("\"healthy\":true"), result.out());
        assertTrue(result.out().contains("\"psi\":0"), result.out());
    }

    @Test
    void emptyWindowIsInsufficientDataAndAlwaysAlerts() {
        CliTestSupport.Result result = cli.run("drift",
                "--baseline-from", "2026-12-01T00:00:00Z",
                "--baseline-to", "2026-12-15T00:00:00Z",
                "--current-from", "2027-02-01T00:00:00Z",
                "--current-to", "2027-03-01T00:00:00Z",
                "--features", "plan", "--min-psi", "0.25");
        assertEquals(1, result.exitCode(), result.out());
        assertTrue(result.out().contains("\"status\":\"insufficient_data\""), result.out());
        assertTrue(result.out().contains("\"psi\":null"), result.out());
        assertTrue(result.out().contains("\"insufficient_data\":[\"plan\"]"), result.out());
        assertTrue(result.out().contains("\"alerts\":[\"plan\"]"), result.out());
    }

    @Test
    void driftNeedsAllFourBoundsAndAValidThreshold() {
        assertEquals(2, cli.run("drift",
                "--baseline-from", "2026-12-01T00:00:00Z",
                "--baseline-to", "2026-12-15T00:00:00Z",
                "--current-from", "2026-12-15T00:00:00Z").exitCode());
        assertEquals(2, drift("--min-psi", "-1").exitCode());
        assertEquals(2, drift("--min-psi", "NaN").exitCode());
        assertEquals(2, drift("--min-psi", "soon").exitCode());
        assertEquals(2, drift("--view", "churn@v9").exitCode());
        assertEquals(2, drift("--features", "nope").exitCode());
    }
}
