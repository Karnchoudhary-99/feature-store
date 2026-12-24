package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliErrorTest {

    @TempDir
    Path dir;

    @Test
    void helpListsCommandsAndNoArgsIsUsageError() {
        CliTestSupport.Result help = CliTestSupport.runRaw("help");
        assertEquals(0, help.exitCode());
        for (String command : List.of(
                "init", "register", "features", "view", "views",
                "ingest", "serve", "ingest-batch", "freshness", "stats")) {
            assertTrue(help.out().contains(command), command + " missing from help");
        }
        CliTestSupport.Result none = CliTestSupport.runRaw();
        assertEquals(2, none.exitCode());
        assertTrue(none.out().contains("usage:"), none.out());
    }

    @Test
    void unknownCommandAndFlagAreUsageErrors() {
        CliTestSupport.Result command = CliTestSupport.runRaw("frobnicate");
        assertEquals(2, command.exitCode());
        assertTrue(command.err().contains("unknown command 'frobnicate'"), command.err());

        CliTestSupport cli = new CliTestSupport(dir.resolve("store.jsonl"));
        cli.run("init");
        CliTestSupport.Result flag = cli.run("features", "--bogus", "x");
        assertEquals(2, flag.exitCode());
        assertTrue(flag.err().contains("unknown flag --bogus"), flag.err());
    }

    @Test
    void missingStoreFlagIsNamed() {
        CliTestSupport.Result result = CliTestSupport.runRaw("features");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("--store"), result.err());
    }

    @Test
    void corruptSnapshotIsReportedNotRepairedSilently() throws IOException {
        Path store = dir.resolve("corrupt.jsonl");
        Files.writeString(store, "{\"kind\":\"header\"}\nnot json\n");
        CliTestSupport.Result result = new CliTestSupport(store).run("stats");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().startsWith("error:"), result.err());
    }

    @Test
    void snapshotWithDerivedFeaturesExplainsWhyCliCannotOpenIt() throws IOException {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.ingest("user-42", "spend_7d", 120, Instant.parse("2026-12-11T00:00:00Z"));
        Path path = dir.resolve("derived.jsonl");
        StoreSnapshot.save(store, path);

        CliTestSupport.Result result = new CliTestSupport(path).run("features");
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("transformations are code"), result.err());
        assertTrue(result.err().contains("opened from Java"), result.err());
    }
}
