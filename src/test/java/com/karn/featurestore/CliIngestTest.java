package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliIngestTest {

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
    }

    @Test
    void ingestPersistsValuesAcrossInvocations() {
        CliTestSupport.Result first = cli.run("ingest",
                "--entity", "user-42", "--feature", "plan", "--value", "pro",
                "--at", "2026-12-01T00:00:00Z");
        assertEquals(0, first.exitCode(), first.err());
        assertTrue(first.out().contains("\"value\":\"pro\""), first.out());
        assertTrue(first.out().contains("\"values\":1"), first.out());

        CliTestSupport.Result second = cli.run("ingest",
                "--entity", "user-42", "--feature", "txn_count_7d", "--value", "12",
                "--at", "2026-12-03T00:00:00Z");
        assertEquals(0, second.exitCode(), second.err());
        assertTrue(second.out().contains("\"value\":12"), second.out());
        assertTrue(cli.run("stats").out().contains("\"entities\":1"));
    }

    @Test
    void epochSecondsAreAcceptedForAt() {
        // 2026-12-01T00:00:00Z
        CliTestSupport.Result result = cli.run("ingest",
                "--entity", "user-42", "--feature", "plan", "--value", "pro",
                "--at", "1796083200");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"event_time\":\"2026-12-01T00:00:00Z\""), result.out());
    }

    @Test
    void atIsRequiredAndMustParse() {
        assertEquals(2, cli.run("ingest",
                "--entity", "user-42", "--feature", "plan", "--value", "pro").exitCode());
        CliTestSupport.Result bad = cli.run("ingest",
                "--entity", "user-42", "--feature", "plan", "--value", "pro",
                "--at", "next tuesday");
        assertEquals(2, bad.exitCode());
        assertTrue(bad.err().contains("ISO-8601"), bad.err());
    }

    @Test
    void unknownFeatureAndWrongTypedValueAreRefused() {
        CliTestSupport.Result unknown = cli.run("ingest",
                "--entity", "user-42", "--feature", "ghost", "--value", "1",
                "--at", "2026-12-01T00:00:00Z");
        assertEquals(2, unknown.exitCode());
        assertTrue(unknown.err().contains("unknown feature 'ghost'"), unknown.err());
        assertTrue(unknown.err().contains("plan"), unknown.err());

        assertEquals(2, cli.run("ingest",
                "--entity", "user-42", "--feature", "txn_count_7d", "--value", "many",
                "--at", "2026-12-01T00:00:00Z").exitCode());
        assertTrue(cli.run("stats").out().contains("\"values\":0"));
    }

    @Test
    void outOfOrderIngestKeepsEventTimeHistory() throws Exception {
        cli.run("ingest", "--entity", "user-42", "--feature", "plan", "--value", "pro",
                "--at", "2026-12-11T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan", "--value", "free",
                "--at", "2026-12-01T00:00:00Z");
        FeatureStore store = StoreSnapshot.load(cli.store());
        assertEquals("free", store.asOf("user-42", "plan",
                java.time.Instant.parse("2026-12-05T00:00:00Z")).orElseThrow().value());
        assertEquals("pro", store.asOf("user-42", "plan",
                java.time.Instant.parse("2026-12-12T00:00:00Z")).orElseThrow().value());
    }
}
