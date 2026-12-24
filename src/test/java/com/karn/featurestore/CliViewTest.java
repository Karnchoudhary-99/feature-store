package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliViewTest {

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
        cli.run("register", "--name", "spend_7d", "--type", "numeric",
                "--default", "0", "--ttl-days", "7");
    }

    @Test
    void publishAndListViewVersionsInOrder() {
        CliTestSupport.Result v1 = cli.run("view",
                "--name", "churn", "--version", "1",
                "--features", "plan,txn_count_7d",
                "--description", "features the churn model was trained on");
        assertEquals(0, v1.exitCode(), v1.err());
        assertTrue(v1.out().contains("\"id\":\"churn@v1\""), v1.out());

        assertEquals(0, cli.run("view",
                "--name", "churn", "--version", "2",
                "--features", "plan,txn_count_7d,spend_7d").exitCode());

        CliTestSupport.Result views = cli.run("views");
        assertEquals(0, views.exitCode(), views.err());
        int first = views.out().indexOf("churn@v1");
        int second = views.out().indexOf("churn@v2");
        assertTrue(first >= 0 && second > first, views.out());
        assertTrue(views.out().contains("\"features\":[\"plan\",\"txn_count_7d\"]"), views.out());

        CliTestSupport.Result filtered = cli.run("views", "--name", "churn");
        assertEquals(0, filtered.exitCode(), filtered.err());
        assertTrue(filtered.out().contains("churn@v2"), filtered.out());
    }

    @Test
    void viewWithUnregisteredFeatureIsRefusedAndLeavesNoTrace() {
        CliTestSupport.Result result = cli.run("view",
                "--name", "churn", "--version", "1", "--features", "plan,ghost");
        assertEquals(2, result.exitCode());
        CliTestSupport.Result views = cli.run("views");
        assertTrue(views.out().contains("\"views\":[]"), views.out());
    }

    @Test
    void republishingSameVersionIsRefused() {
        cli.run("view", "--name", "churn", "--version", "1", "--features", "plan");
        CliTestSupport.Result again = cli.run("view",
                "--name", "churn", "--version", "1", "--features", "plan,spend_7d");
        assertEquals(2, again.exitCode());
    }

    @Test
    void badVersionAndEmptyFeatureEntryAreUsageErrors() {
        assertEquals(2, cli.run("view",
                "--name", "churn", "--version", "0", "--features", "plan").exitCode());
        assertEquals(2, cli.run("view",
                "--name", "churn", "--version", "one", "--features", "plan").exitCode());
        CliTestSupport.Result empty = cli.run("view",
                "--name", "churn", "--version", "1", "--features", "plan,,spend_7d");
        assertEquals(2, empty.exitCode());
        assertTrue(empty.err().contains("empty entry"), empty.err());
    }

    @Test
    void viewsForUnknownNameIsAnError() {
        CliTestSupport.Result result = cli.run("views", "--name", "ghost");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("no view named 'ghost'"), result.err());
    }
}
