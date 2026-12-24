package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliInitRegisterTest {

    @TempDir
    Path dir;

    private CliTestSupport cli;

    @BeforeEach
    void setUp() {
        cli = new CliTestSupport(dir.resolve("store.jsonl"));
    }

    @Test
    void initCreatesEmptyStoreAndRefusesOverwrite() {
        CliTestSupport.Result created = cli.run("init");
        assertEquals(0, created.exitCode(), created.err());
        assertTrue(created.out().contains("\"created\":true"), created.out());
        assertTrue(Files.exists(cli.store()));

        CliTestSupport.Result again = cli.run("init");
        assertEquals(2, again.exitCode());
        assertTrue(again.err().contains("already exists"), again.err());

        assertEquals(0, cli.run("init", "--force").exitCode());
    }

    @Test
    void commandsOnMissingStoreFailWithInitHint() {
        CliTestSupport.Result result = cli.run("features");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("run init first"), result.err());
    }

    @Test
    void registerPersistsTypedFeaturesWithTtl() {
        cli.run("init");
        CliTestSupport.Result numeric = cli.run("register",
                "--name", "txn_count_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "7");
        assertEquals(0, numeric.exitCode(), numeric.err());
        assertTrue(numeric.out().contains("\"ttl\":\"PT168H\""), numeric.out());

        assertEquals(0, cli.run("register",
                "--name", "plan", "--type", "categorical", "--default", "free").exitCode());
        assertEquals(0, cli.run("register",
                "--name", "is_premium", "--type", "boolean", "--default", "false",
                "--ttl-hours", "24").exitCode());

        CliTestSupport.Result features = cli.run("features");
        assertEquals(0, features.exitCode(), features.err());
        assertTrue(features.out().contains("\"name\":\"txn_count_7d\""), features.out());
        assertTrue(features.out().contains("\"name\":\"plan\""), features.out());
        assertTrue(features.out().contains("\"default\":\"free\""), features.out());
        assertTrue(features.out().contains("\"default\":false"), features.out());
        assertTrue(features.out().contains("\"ttl\":null"), features.out());

        CliTestSupport.Result stats = cli.run("stats");
        assertTrue(stats.out().contains("\"features\":3"), stats.out());
    }

    @Test
    void registerRejectsBadTypeDefaultAndDuplicate() {
        cli.run("init");
        assertEquals(2, cli.run("register",
                "--name", "x", "--type", "text", "--default", "a").exitCode());
        CliTestSupport.Result badDefault = cli.run("register",
                "--name", "x", "--type", "numeric", "--default", "abc");
        assertEquals(2, badDefault.exitCode());
        assertTrue(badDefault.err().contains("needs a number"), badDefault.err());
        assertEquals(2, cli.run("register",
                "--name", "x", "--type", "boolean", "--default", "yes").exitCode());

        cli.run("register", "--name", "plan", "--type", "categorical", "--default", "free");
        CliTestSupport.Result duplicate = cli.run("register",
                "--name", "plan", "--type", "categorical", "--default", "pro");
        assertEquals(2, duplicate.exitCode());
        assertTrue(duplicate.err().contains("already registered"), duplicate.err());
    }

    @Test
    void registerRejectsConflictingOrBadTtl() {
        cli.run("init");
        assertEquals(2, cli.run("register",
                "--name", "x", "--type", "numeric", "--default", "0",
                "--ttl-days", "7", "--ttl-hours", "24").exitCode());
        assertEquals(2, cli.run("register",
                "--name", "x", "--type", "numeric", "--default", "0",
                "--ttl-days", "0").exitCode());
        assertEquals(2, cli.run("register",
                "--name", "x", "--type", "numeric", "--default", "0",
                "--ttl-days", "seven").exitCode());
    }

    @Test
    void failedRegisterLeavesStoreUnchanged() {
        cli.run("init");
        cli.run("register", "--name", "plan", "--type", "categorical", "--default", "free");
        assertEquals(2, cli.run("register",
                "--name", "Bad Name", "--type", "numeric", "--default", "0").exitCode());
        CliTestSupport.Result stats = cli.run("stats");
        assertTrue(stats.out().contains("\"features\":1"), stats.out());
    }
}
