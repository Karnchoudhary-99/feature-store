package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliTrainingSetTest {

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
        cli.run("view", "--name", "churn", "--version", "1",
                "--features", "plan,txn_count_7d");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan", "--value", "free",
                "--at", "2026-12-01T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "plan", "--value", "pro",
                "--at", "2026-12-11T00:00:00Z");
        cli.run("ingest", "--entity", "user-42", "--feature", "txn_count_7d", "--value", "12",
                "--at", "2026-12-03T00:00:00Z");
    }

    private Path labels(String name, String content) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, content);
        return file;
    }

    @Test
    void exportJoinsLabelsPointInTimeAndSummarisesDefaults() throws IOException {
        Path labels = labels("labels.csv", """
                entity_id,event_time,label
                user-42,2026-12-05T00:00:00Z,false
                user-42,2026-12-21T00:00:00Z,true
                user-99,2026-12-05T00:00:00Z,true
                """);
        Path out = dir.resolve("train.csv");
        CliTestSupport.Result result = cli.run("training-set",
                "--labels", labels.toString(), "--view", "churn@v1",
                "--out", out.toString());
        assertEquals(0, result.exitCode(), result.err());
        // Dec 5 row sees free + fresh 12 (pro only exists from Dec 11);
        // Dec 21 row sees pro with the txn count stale-defaulted;
        // the unknown entity defaults everything, named.
        assertEquals("""
                entity_id,event_time,label,plan,txn_count_7d,defaulted_features
                user-42,2026-12-05T00:00:00Z,false,free,12,
                user-42,2026-12-21T00:00:00Z,true,pro,0,txn_count_7d
                user-99,2026-12-05T00:00:00Z,true,free,0,plan;txn_count_7d
                """, Files.readString(out));
        assertTrue(result.out().contains("\"view\":\"churn@v1\""), result.out());
        assertTrue(result.out().contains("\"rows\":3"), result.out());
        assertTrue(result.out().contains("\"fully_observed_rows\":1"), result.out());
        assertTrue(result.out().contains(
                "\"defaulted_counts\":{\"plan\":1,\"txn_count_7d\":2}"), result.out());
    }

    @Test
    void jsonlLabelsToJsonlOutWithAdHocFeatures() throws IOException {
        Path labels = labels("labels.jsonl",
                "{\"entity_id\":\"user-42\",\"event_time\":\"2026-12-05T00:00:00Z\","
                        + "\"label\":\"kept\"}\n");
        Path out = dir.resolve("train.jsonl");
        CliTestSupport.Result result = cli.run("training-set",
                "--labels", labels.toString(), "--features", "plan",
                "--out", out.toString());
        assertEquals(0, result.exitCode(), result.err());
        assertEquals("{\"entity_id\":\"user-42\",\"event_time\":\"2026-12-05T00:00:00Z\","
                + "\"label\":\"kept\",\"plan\":\"free\",\"defaulted_features\":[]}\n",
                Files.readString(out));
        assertTrue(result.out().contains("\"view\":null"), result.out());
    }

    @Test
    void badLabelRowRefusesWholeExportAndWritesNothing() throws IOException {
        Path labels = labels("labels.csv", """
                entity_id,event_time,label
                user-42,2026-12-05T00:00:00Z,false
                user-7,not-a-time,true
                """);
        Path out = dir.resolve("train.csv");
        CliTestSupport.Result result = cli.run("training-set",
                "--labels", labels.toString(), "--view", "churn@v1",
                "--out", out.toString());
        assertEquals(2, result.exitCode());
        assertTrue(result.err().contains("line 3"), result.err());
        assertFalse(Files.exists(out), "a refused export must not leave a partial file");
    }

    @Test
    void refusesToOverwriteOutputWithoutForce() throws IOException {
        Path labels = labels("labels.csv", """
                entity_id,event_time,label
                user-42,2026-12-05T00:00:00Z,false
                """);
        Path out = dir.resolve("train.csv");
        Files.writeString(out, "previous export\n");
        CliTestSupport.Result refused = cli.run("training-set",
                "--labels", labels.toString(), "--view", "churn@v1",
                "--out", out.toString());
        assertEquals(2, refused.exitCode());
        assertEquals("previous export\n", Files.readString(out));
        CliTestSupport.Result forced = cli.run("training-set",
                "--labels", labels.toString(), "--view", "churn@v1",
                "--out", out.toString(), "--force");
        assertEquals(0, forced.exitCode(), forced.err());
        assertTrue(Files.readString(out).contains("user-42"), Files.readString(out));
    }

    @Test
    void exactlyOneOfViewOrFeaturesAndUnpublishedPinIsAnError() throws IOException {
        Path labels = labels("labels.csv",
                "entity_id,event_time,label\nuser-42,2026-12-05T00:00:00Z,false\n");
        Path out = dir.resolve("train.csv");
        assertEquals(2, cli.run("training-set", "--labels", labels.toString(),
                "--out", out.toString()).exitCode());
        assertEquals(2, cli.run("training-set", "--labels", labels.toString(),
                "--view", "churn@v1", "--features", "plan",
                "--out", out.toString()).exitCode());
        CliTestSupport.Result unpublished = cli.run("training-set",
                "--labels", labels.toString(), "--view", "churn@v9",
                "--out", out.toString());
        assertEquals(2, unpublished.exitCode());
        assertFalse(Files.exists(out));
    }

    @Test
    void formatsComeFromExtensionsOrFlagsNeverGuessed() throws IOException {
        Path labels = labels("labels.txt",
                "entity_id,event_time,label\nuser-42,2026-12-05T00:00:00Z,false\n");
        Path out = dir.resolve("train.csv");
        assertEquals(2, cli.run("training-set", "--labels", labels.toString(),
                "--view", "churn@v1", "--out", out.toString()).exitCode());
        CliTestSupport.Result flagged = cli.run("training-set",
                "--labels", labels.toString(), "--labels-format", "csv",
                "--view", "churn@v1", "--out", out.toString());
        assertEquals(0, flagged.exitCode(), flagged.err());
        assertEquals(2, cli.run("training-set", "--labels", labels.toString(),
                "--labels-format", "parquet", "--view", "churn@v1",
                "--out", dir.resolve("other.csv").toString()).exitCode());
    }

    @Test
    void labelTypePinAndMissingLabelsFile() throws IOException {
        Path labels = labels("labels.csv",
                "entity_id,event_time,label\nuser-42,2026-12-05T00:00:00Z,007\n");
        Path out = dir.resolve("train.csv");
        CliTestSupport.Result result = cli.run("training-set",
                "--labels", labels.toString(), "--label-type", "string",
                "--features", "plan", "--out", out.toString());
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(Files.readString(out).contains(",007,"), Files.readString(out));
        assertEquals(2, cli.run("training-set",
                "--labels", dir.resolve("nope.csv").toString(),
                "--view", "churn@v1", "--out", dir.resolve("x.csv").toString()).exitCode());
    }

    @Test
    void exportDoesNotMutateTheStore() throws IOException {
        String before = Files.readString(cli.store());
        Path labels = labels("labels.csv",
                "entity_id,event_time,label\nuser-42,2026-12-05T00:00:00Z,false\n");
        assertEquals(0, cli.run("training-set", "--labels", labels.toString(),
                "--view", "churn@v1", "--out", dir.resolve("train.csv").toString()).exitCode());
        assertEquals(before, Files.readString(cli.store()));
    }
}
