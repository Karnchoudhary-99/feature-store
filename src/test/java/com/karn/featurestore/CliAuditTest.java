package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The audit log from the shell: every CLI mutation is recorded in
 * the snapshot it saves, so a later {@code audit} command — a
 * separate process, a separate load — sees the whole history.
 */
class CliAuditTest {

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
        cli.run("ingest", "--entity", "user-42", "--feature", "plan",
                "--value", "pro", "--at", "2026-12-01T00:00:00Z");
    }

    @Test
    void theWholeLogIsThereAcrossInvocations() {
        CliTestSupport.Result result = cli.run("audit");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"count\":4"), result.out());
        assertTrue(result.out().contains("\"last_sequence\":4"), result.out());
        assertTrue(result.out().contains("\"action\":\"FEATURE_REGISTERED\""), result.out());
        assertTrue(result.out().contains("\"subject\":\"churn@v1\""), result.out());
        assertTrue(result.out().contains("\"action\":\"VALUE_INGESTED\""), result.out());
        assertFalse(result.out().contains("user-42"),
                "the log never carries an entity id: " + result.out());
    }

    @Test
    void readingTheLogDoesNotExtendIt() {
        cli.run("audit");
        CliTestSupport.Result result = cli.run("audit");
        assertTrue(result.out().contains("\"count\":4"), result.out());
    }

    @Test
    void filterByActionAcceptsHyphenatedNames() {
        CliTestSupport.Result result = cli.run("audit", "--action", "feature-registered");
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().contains("\"count\":2"), result.out());
        assertFalse(result.out().contains("VIEW_PUBLISHED"), result.out());
    }

    @Test
    void filterBySubject() {
        CliTestSupport.Result result = cli.run("audit", "--subject", "plan");
        assertTrue(result.out().contains("\"count\":2"), result.out());
        assertTrue(result.out().contains("\"last_sequence\":4"), result.out());
    }

    @Test
    void sinceIsThePollingRead() {
        CliTestSupport.Result result = cli.run("audit", "--since", "3");
        assertTrue(result.out().contains("\"count\":1"), result.out());
        assertTrue(result.out().contains("\"sequence\":4"), result.out());
        CliTestSupport.Result none = cli.run("audit", "--since", "4");
        assertTrue(none.out().contains("\"count\":0"), none.out());
    }

    @Test
    void limitKeepsTheNewestEvents() {
        CliTestSupport.Result result = cli.run("audit", "--limit", "2");
        assertTrue(result.out().contains("\"count\":2"), result.out());
        assertTrue(result.out().contains("\"sequence\":3"), result.out());
        assertTrue(result.out().contains("\"sequence\":4"), result.out());
        assertFalse(result.out().contains("\"sequence\":2"), result.out());
    }

    @Test
    void filtersCombine() {
        CliTestSupport.Result result = cli.run(
                "audit", "--action", "VALUE_INGESTED", "--subject", "txn_count_7d");
        assertTrue(result.out().contains("\"count\":0"), result.out());
    }

    @Test
    void anUnknownActionIsAnErrorNotAnEmptyLog() {
        CliTestSupport.Result result = cli.run("audit", "--action", "feature-deleted");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("unknown audit action"), result.err());
        assertTrue(result.err().contains("FEATURE_REGISTERED"), result.err());
    }

    @Test
    void badSinceAndLimitAreUsageErrors() {
        assertEquals(2, cli.run("audit", "--since", "-1").exitCode());
        assertEquals(2, cli.run("audit", "--since", "soon").exitCode());
        assertEquals(2, cli.run("audit", "--limit", "0").exitCode());
    }

    @Test
    void helpNamesTheCommand() {
        CliTestSupport.Result result = CliTestSupport.runRaw("help");
        assertEquals(0, result.exitCode());
        assertTrue(result.out().contains("audit"), result.out());
    }
}
