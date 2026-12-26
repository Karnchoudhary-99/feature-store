package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The store under concurrent load: many writers ingesting while many
 * readers serve. Every operation is atomic under the store lock, so
 * no update is lost, no read observes a half-applied write, and the
 * audit sequence stays gapless no matter how appends interleave.
 */
class ConcurrentIngestServeTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private static FeatureStore seeded() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "txn_count_7d")));
        return store;
    }

    /** Runs every task from a common start gate and collects results. */
    private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void parallelIngestionLosesNothingAndAuditStaysGapless() throws Exception {
        FeatureStore store = seeded();
        int writers = 8;
        int perWriter = 250;
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int w = 0; w < writers; w++) {
            int writer = w;
            tasks.add(() -> {
                for (int i = 0; i < perWriter; i++) {
                    store.ingest("user-" + writer + "-" + i, "txn_count_7d", i, T0);
                }
                return null;
            });
        }
        race(tasks);

        assertEquals(writers * perWriter, store.entityIds().size());
        for (int w = 0; w < writers; w++) {
            assertEquals(249.0, store.latest("user-" + w + "-249", "txn_count_7d")
                    .orElseThrow().value());
        }
        List<AuditEvent> log = store.auditLog();
        for (int i = 0; i < log.size(); i++) {
            assertEquals(i + 1L, log.get(i).sequence(),
                    "audit sequence must be gapless under concurrent appends");
        }
        assertEquals(writers * perWriter,
                store.auditLog(AuditAction.VALUE_INGESTED).size());
    }

    @Test
    void readersServeWholeVectorsWhileWritersIngest() throws Exception {
        FeatureStore store = seeded();
        store.ingest("user-42", "plan", "pro", T0);
        store.ingest("user-42", "txn_count_7d", 12, T0);

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int w = 0; w < 4; w++) {
            int writer = w;
            tasks.add(() -> {
                for (int i = 0; i < 200; i++) {
                    store.ingest("writer-" + writer, "txn_count_7d", i,
                            T0.plusSeconds(i));
                }
                return null;
            });
        }
        for (int r = 0; r < 4; r++) {
            tasks.add(() -> {
                for (int i = 0; i < 200; i++) {
                    FeatureVector vector = store.vector("user-42", "churn", 1, T0);
                    // The pinned row never changes: a torn read would
                    // show a default or a mismatched pair.
                    assertEquals("pro", vector.get("plan"));
                    assertEquals(12.0, vector.get("txn_count_7d"));
                    assertTrue(vector.defaulted().isEmpty());
                    store.freshness(T0);
                    store.auditSince(0);
                }
                return null;
            });
        }
        race(tasks);
        assertEquals(5, store.entityIds().size());
    }

    @Test
    void concurrentWritesToOneEntityKeepTheLatestEventTime() throws Exception {
        FeatureStore store = seeded();
        int writers = 8;
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int w = 0; w < writers; w++) {
            int writer = w;
            tasks.add(() -> {
                // Each writer owns one event-time slot; arrival order
                // must not matter, history is keyed by event time.
                store.ingest("user-42", "txn_count_7d", writer,
                        T0.plusSeconds(writer));
                return null;
            });
        }
        race(tasks);
        assertEquals(7.0, store.latest("user-42", "txn_count_7d").orElseThrow().value());
        assertEquals(3.0, store.asOf("user-42", "txn_count_7d", T0.plusSeconds(3))
                .orElseThrow().value());
    }
}
