package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliBatchTest {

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

    private Path write(String name, String text) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, text);
        return file;
    }

    @Test
    void csvBatchLandsGoodRowsAndReportsBadOnesWithExit1() throws IOException {
        Path csv = write("backfill.csv", """
                entity_id,feature,value,event_time
                user-42,plan,pro,2026-12-11T00:00:00Z
                user-42,txn_count_7d,many,2026-12-11T00:00:00Z
                user-7,plan,free,2026-12-11T00:00:00Z
                """);
        CliTestSupport.Result result = cli.run("ingest-batch", "--file", csv.toString());
        assertEquals(1, result.exitCode(), result.out());
        assertTrue(result.out().contains("\"ingested\":2"), result.out());
        assertTrue(result.out().contains("\"rejected\":1"), result.out());
        assertTrue(result.out().contains("\"line\":3"), result.out());
        // The good rows were saved despite the rejected neighbour.
        assertTrue(cli.run("stats").out().contains("\"values\":2"));
    }

    @Test
    void jsonlBatchAllGoodExits0() throws IOException {
        Path jsonl = write("rows.jsonl", """
                {"entity_id":"user-42","feature":"plan","value":"pro","event_time":"2026-12-11T00:00:00Z"}
                {"entity_id":"user-42","feature":"txn_count_7d","value":12,"event_time":"2026-12-11T00:00:00Z"}
                """);
        CliTestSupport.Result result = cli.run("ingest-batch", "--file", jsonl.toString());
        assertEquals(0, result.exitCode(), result.out());
        assertTrue(result.out().contains("\"format\":\"jsonl\""), result.out());
        assertTrue(result.out().contains("\"errors\":[]"), result.out());
    }

    @Test
    void explicitFormatOverridesExtension() throws IOException {
        Path file = write("rows.txt",
                "entity_id,feature,value,event_time\n"
                        + "user-42,plan,pro,2026-12-11T00:00:00Z\n");
        assertEquals(2, cli.run("ingest-batch", "--file", file.toString()).exitCode());
        CliTestSupport.Result result = cli.run("ingest-batch",
                "--file", file.toString(), "--format", "csv");
        assertEquals(0, result.exitCode(), result.out());
    }

    @Test
    void missingFileAndBadFormatAreUsageErrors() {
        assertEquals(2, cli.run("ingest-batch",
                "--file", dir.resolve("nope.csv").toString()).exitCode());
        assertEquals(2, cli.run("ingest-batch",
                "--file", dir.resolve("x.csv").toString(), "--format", "xml").exitCode());
    }

    @Test
    void badCsvHeaderIsFileLevelErrorAndSavesNothing() throws IOException {
        Path csv = write("bad.csv", "entity,feature,value,event_time\nuser-42,plan,pro,x\n");
        CliTestSupport.Result result = cli.run("ingest-batch", "--file", csv.toString());
        assertEquals(2, result.exitCode());
        assertTrue(cli.run("stats").out().contains("\"values\":0"));
    }
}
