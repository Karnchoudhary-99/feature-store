package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Atomicity under races: the check-then-act sequences the store
 * promises (a name registers once, a view version publishes once, a
 * batch lands whole, a snapshot describes one instant) must hold when
 * threads contend, not just when calls arrive one at a time.
 */
class ConcurrentAtomicityTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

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
    void racingRegistrationsOfOneNameProduceExactlyOneWinner() throws Exception {
        FeatureStore store = new FeatureStore();
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> {
                try {
                    store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
                    return true;
                } catch (IllegalStateException alreadyRegistered) {
                    return false;
                }
            });
        }
        List<Boolean> outcomes = race(tasks);
        assertEquals(1, outcomes.stream().filter(won -> won).count());
        assertEquals(List.of("plan"), store.featureNames());
        assertEquals(1, store.auditLog(AuditAction.FEATURE_REGISTERED).size());
    }

    @Test
    void racingViewPublicationsOfOneVersionProduceExactlyOneWinner()
            throws Exception {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> {
                try {
                    store.registerView(new FeatureView("churn", 1, List.of("plan")));
                    return true;
                } catch (IllegalStateException alreadyPublished) {
                    return false;
                }
            });
        }
        List<Boolean> outcomes = race(tasks);
        assertEquals(1, outcomes.stream().filter(won -> won).count());
        assertEquals(List.of(1), store.viewVersions("churn"));
    }

    @Test
    void aBatchIsNeverObservedHalfLanded() throws Exception {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        int rows = 2_000;
        StringBuilder csv = new StringBuilder("entity_id,feature,value,event_time\n");
        for (int i = 0; i < rows; i++) {
            csv.append("user-").append(i).append(",txn_count_7d,").append(i)
                    .append(",2026-12-01T00:00:00Z\n");
        }

        Set<Integer> observed = ConcurrentHashMap.newKeySet();
        AtomicBoolean batchDone = new AtomicBoolean();
        Thread reader = new Thread(() -> {
            while (!batchDone.get()) {
                observed.add(store.entityIds().size());
            }
            observed.add(store.entityIds().size());
        });
        reader.start();
        BatchIngestResult result = store.ingestCsv(csv.toString());
        batchDone.set(true);
        reader.join(TimeUnit.SECONDS.toMillis(30));

        assertEquals(rows, result.ingested());
        assertTrue(observed.stream().allMatch(size -> size == 0 || size == rows),
                "reader observed a partial batch: " + observed);
    }

    @Test
    void snapshotCapturedDuringIngestionRestoresCleanly() throws Exception {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        AtomicInteger written = new AtomicInteger();
        AtomicBoolean stop = new AtomicBoolean();
        Thread writer = new Thread(() -> {
            int batch = 0;
            while (!stop.get()) {
                // Batch-ingest a bounded entity set at one instant:
                // the store (and its audit log, one event per batch)
                // stays small enough to capture repeatedly while the
                // writer still contends for every capture.
                StringBuilder csv =
                        new StringBuilder("entity_id,feature,value,event_time\n");
                for (int i = 0; i < 200; i++) {
                    csv.append("user-").append((batch * 200 + i) % 5_000)
                            .append(",txn_count_7d,").append(i)
                            .append(",2026-12-01T00:00:00Z\n");
                }
                store.ingestCsv(csv.toString());
                written.set(++batch);
            }
        });
        writer.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (written.get() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            assertTrue(written.get() > 0, "writer never landed a batch");
            // Every capture must be a store that could have existed:
            // restore verifies the closing counts against the body, so
            // a torn capture (values from after the counts, audit from
            // before them) is refused here.
            for (int capture = 0; capture < 12; capture++) {
                String snapshot = StoreSnapshot.capture(store);
                FeatureStore restored = StoreSnapshot.restore(snapshot);
                SnapshotStats stats = StoreSnapshot.stats(restored);
                assertEquals(stats.entities(), restored.entityIds().size());
                assertEquals(stats.values(), restored.entityIds().size(),
                        "one value per entity in this fixture");
            }
        } finally {
            stop.set(true);
            writer.join(TimeUnit.SECONDS.toMillis(30));
        }
        assertTrue(written.get() > 0, "writer never ran");
    }

    @Test
    void erasureAndCompactionRaceServingWithoutCorruption() throws Exception {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        for (int i = 0; i < 100; i++) {
            store.ingest("user-" + i, "txn_count_7d", i, T0.plusSeconds(i));
        }
        List<Callable<Void>> tasks = new ArrayList<>();
        tasks.add(() -> {
            for (int i = 0; i < 50; i++) {
                store.eraseEntity("user-" + i);
            }
            return null;
        });
        tasks.add(() -> {
            for (int i = 0; i < 50; i++) {
                store.compact(T0.plusSeconds(50));
            }
            return null;
        });
        for (int r = 0; r < 4; r++) {
            tasks.add(() -> {
                for (int i = 0; i < 200; i++) {
                    // Whatever the interleaving, a served value is a
                    // real ingested value or the declared default.
                    FeatureVector vector =
                            store.vector("user-99", List.of("txn_count_7d"), T0);
                    double value = (Double) vector.get("txn_count_7d");
                    assertTrue(value == 0.0 || value == 99.0,
                            "torn read served " + value);
                }
                return null;
            });
        }
        race(tasks);
        assertEquals(50, store.entityIds().size());
        assertEquals(99.0, store.latest("user-99", "txn_count_7d").orElseThrow().value());
    }
}
