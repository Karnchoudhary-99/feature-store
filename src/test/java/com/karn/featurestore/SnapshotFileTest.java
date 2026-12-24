package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotFileTest {

    @TempDir
    Path dir;

    private FeatureStore sampleStore() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.ingest("user-42", "plan", "pro", Instant.parse("2026-12-01T00:00:00Z"));
        return store;
    }

    @Test
    void saveAndLoadThroughDisk() throws IOException {
        Path path = dir.resolve("nested/store.snapshot.jsonl");
        SnapshotStats written = StoreSnapshot.save(sampleStore(), path);
        assertEquals(new SnapshotStats(3, 1, 0, 1, 1), written);
        assertTrue(Files.exists(path), "parent directories are created");

        FeatureStore back = StoreSnapshot.load(path, Map.of(
                "avg_txn_value", Transformations.ratio("spend_7d", "txn_count_7d")));
        assertEquals("pro", back.latest("user-42", "plan").orElseThrow().value());
        assertEquals(List.of("avg_txn_value"), back.derivedNames());
    }

    @Test
    void savingAgainReplacesAtomicallyAndLeavesNoTempFile() throws IOException {
        Path path = dir.resolve("store.snapshot.jsonl");
        StoreSnapshot.save(sampleStore(), path);
        FeatureStore bigger = sampleStore();
        bigger.ingest("user-7", "plan", "team", Instant.parse("2026-12-02T00:00:00Z"));
        StoreSnapshot.save(bigger, path);

        FeatureStore back = StoreSnapshot.load(path, Map.of(
                "avg_txn_value", Transformations.ratio("spend_7d", "txn_count_7d")));
        assertEquals(2, back.entityIds().size());
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(List.of(path), files.toList(), "no temp file left behind");
        }
    }

    @Test
    void checkedInExampleSnapshotLoads() throws IOException {
        // The example in examples/ is documentation; keep it honest.
        FeatureStore back = StoreSnapshot.load(Path.of("examples/snapshot.jsonl"));
        assertEquals(List.of(1), back.viewVersions("churn"));
        assertEquals("pro", back.latest("user-42", "plan").orElseThrow().value());
        assertEquals("free", back.asOf("user-42", "plan",
                Instant.parse("2026-12-05T00:00:00Z")).orElseThrow().value());
    }

    @Test
    void loadingAMissingFileFailsLoudly() {
        assertThrows(IOException.class,
                () -> StoreSnapshot.load(dir.resolve("nope.snapshot.jsonl")));
    }
}
