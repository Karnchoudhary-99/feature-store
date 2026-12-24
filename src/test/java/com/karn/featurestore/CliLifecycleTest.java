package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliLifecycleTest {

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
        cli.run("ingest", "--entity", "user-42", "--feature", "plan", "--value", "free",
                "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan", "--value", "pro",
                "--at", "2026-12-11T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d", "--value", "1",
                "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d", "--value", "5",
                "--at", "2026-12-03T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d", "--value", "12",
                "--at", "2026-12-05T00:00:00Z");
        cli.run("ingest", "--entity", "user-7", "--feature", "plan", "--value", "team",
                "--at", "2026-12-02T00:00:00Z");
    }

    @Test
    void eraseRemovesTheEntityAndReportsCounts() {
        CliTestSupport.Result result = cli.run("erase", "--entity", "user-42");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"existed\":true"), result.out());
        assertTrue(result.out().contains("\"values_removed\":5"), result.out());
        assertTrue(result.out().contains(
                "\"features_affected\":[\"plan\",\"txn_count_7d\"]"), result.out());
        assertTrue(result.out().contains("\"entities\":1"), result.out());

        // Serving the erased entity defaults visibly, like an unknown one.
        CliTestSupport.Result served = cli.run("serve",
                "--entity", "user-42", "--features", "plan,txn_count_7d",
                "--at", "2026-12-12T00:00:00Z");
        assertTrue(served.out().contains("\"plan\":\"free\""), served.out());
        assertTrue(served.out().contains(
                "\"defaulted\":[\"plan\",\"txn_count_7d\"]"), served.out());
        // The other entity is untouched.
        CliTestSupport.Result other = cli.run("serve",
                "--entity", "user-7", "--features", "plan",
                "--at", "2026-12-12T00:00:00Z");
        assertTrue(other.out().contains("\"plan\":\"team\""), other.out());
    }

    @Test
    void eraseIsIdempotentAndExitsZeroForUnknownEntities() {
        cli.run("erase", "--entity", "user-42");
        CliTestSupport.Result again = cli.run("erase", "--entity", "user-42");
        assertEquals(0, again.exitCode(), again.err());
        assertTrue(again.out().contains("\"existed\":false"), again.out());
        assertTrue(again.out().contains("\"values_removed\":0"), again.out());

        CliTestSupport.Result unknown = cli.run("erase", "--entity", "user-99");
        assertEquals(0, unknown.exitCode(), unknown.err());
        assertTrue(unknown.out().contains("\"existed\":false"), unknown.out());
    }

    @Test
    void eraseOneFeatureLeavesTheRest() {
        CliTestSupport.Result result = cli.run("erase",
                "--entity", "user-42", "--feature", "plan");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"feature\":\"plan\""), result.out());
        assertTrue(result.out().contains("\"values_removed\":2"), result.out());
        CliTestSupport.Result served = cli.run("serve",
                "--entity", "user-42", "--features", "plan,txn_count_7d",
                "--at", "2026-12-06T00:00:00Z");
        assertTrue(served.out().contains("\"txn_count_7d\":12"), served.out());
        assertTrue(served.out().contains("\"defaulted\":[\"plan\"]"), served.out());
    }

    @Test
    void eraseUnknownFeatureIsAnError() {
        CliTestSupport.Result result = cli.run("erase",
                "--entity", "user-42", "--feature", "nope");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("unknown feature 'nope'"), result.err());
    }

    @Test
    void compactDropsOlderHistoryKeepingTheCutoffValue() {
        CliTestSupport.Result result = cli.run("compact",
                "--before", "2026-12-04T00:00:00Z");
        assertEquals(0, result.exitCode(), result.err());
        // txn d1 drops behind the d3 anchor; plan free(d1) is a sole
        // pre-cutoff anchor, so only one value goes.
        assertTrue(result.out().contains("\"values_removed\":1"), result.out());
        assertTrue(result.out().contains("\"anchors_kept\":1"), result.out());
        assertTrue(result.out().contains("\"values\":5"), result.out());

        // Point-in-time at the cutoff still reads the anchor value.
        CliTestSupport.Result served = cli.run("serve",
                "--entity", "user-42", "--features", "txn_count_7d",
                "--at", "2026-12-04T00:00:00Z");
        assertTrue(served.out().contains("\"txn_count_7d\":5"), served.out());
        assertTrue(served.out().contains("\"defaulted\":[]"), served.out());
    }

    @Test
    void compactOneFeatureOnly() {
        CliTestSupport.Result result = cli.run("compact",
                "--before", "2026-12-12T00:00:00Z", "--feature", "plan");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"feature\":\"plan\""), result.out());
        // plan free(d1) drops behind pro(d11); txn history untouched.
        assertTrue(result.out().contains("\"values_removed\":1"), result.out());
        CliTestSupport.Result served = cli.run("serve",
                "--entity", "user-42", "--features", "txn_count_7d",
                "--at", "2026-12-02T00:00:00Z");
        assertTrue(served.out().contains("\"txn_count_7d\":1"), served.out());
    }

    @Test
    void compactRequiresAnExplicitCutoff() {
        CliTestSupport.Result result = cli.run("compact");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("missing required flag --before"), result.err());
    }
}
