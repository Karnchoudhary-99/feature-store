package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * The read side of the lock contract: serving reads run in parallel
 * (a derived transformation is the observable proof — two reads are
 * inside it at once), a queued writer is not starved by later readers,
 * and a transformation that tries to mutate the store is refused
 * instead of deadlocking on a read-to-write upgrade.
 */
class ConcurrentReadTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void twoServingReadsRunInsideOneTransformationAtOnce() throws Exception {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        CountDownLatch bothInside = new CountDownLatch(2);
        store.registerDerived(new DerivedFeature(
                new FeatureDef("double_spend", FeatureType.NUMERIC, 0),
                List.of("spend_7d"),
                inputs -> {
                    bothInside.countDown();
                    try {
                        // Only reachable if the second read is not
                        // queued behind the first: under a single
                        // exclusive lock this await times out.
                        if (!bothInside.await(10, TimeUnit.SECONDS)) {
                            return -1;
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return -1;
                    }
                    return ((Number) inputs.get("spend_7d")).doubleValue() * 2;
                }));
        store.ingest("user-42", "spend_7d", 21, T0);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Double> first = pool.submit(() -> (Double) store
                    .latest("user-42", "double_spend").orElseThrow().value());
            Future<Double> second = pool.submit(() -> (Double) store
                    .latest("user-42", "double_spend").orElseThrow().value());
            assertEquals(42.0, first.get(15, TimeUnit.SECONDS));
            assertEquals(42.0, second.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aQueuedWriterIsNotStarvedByLaterReaders() throws Exception {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        CountDownLatch readInside = new CountDownLatch(1);
        CountDownLatch releaseRead = new CountDownLatch(1);
        store.registerDerived(new DerivedFeature(
                new FeatureDef("double_spend", FeatureType.NUMERIC, 0),
                List.of("spend_7d"),
                inputs -> {
                    readInside.countDown();
                    try {
                        releaseRead.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return ((Number) inputs.get("spend_7d")).doubleValue() * 2;
                }));
        store.ingest("user-42", "spend_7d", 21, T0);

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<?> slowRead = pool.submit(
                    () -> store.latest("user-42", "double_spend"));
            assertTrue(readInside.await(10, TimeUnit.SECONDS));

            Future<?> writer = pool.submit(() -> {
                store.ingest("user-42", "spend_7d", 100, T0.plusSeconds(1));
                return null;
            });
            // Give the writer time to queue behind the slow read, then
            // arrive with a fresh reader: fair locking puts the queued
            // writer first, so neither completes until the read ends.
            Thread.sleep(300);
            Future<?> lateRead = pool.submit(
                    () -> store.latest("user-42", "spend_7d"));
            Thread.sleep(300);
            assertFalse(writer.isDone(), "writer ran during a read");
            assertFalse(lateRead.isDone(),
                    "late reader jumped ahead of the queued writer");

            releaseRead.countDown();
            slowRead.get(15, TimeUnit.SECONDS);
            writer.get(15, TimeUnit.SECONDS);
            lateRead.get(15, TimeUnit.SECONDS);
            assertEquals(100.0,
                    store.latest("user-42", "spend_7d").orElseThrow().value());
        } finally {
            releaseRead.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aTransformationThatMutatesTheStoreDefaultsInsteadOfDeadlocking() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        AtomicReference<FeatureStore> self = new AtomicReference<>(store);
        store.registerDerived(new DerivedFeature(
                new FeatureDef("sneaky", FeatureType.NUMERIC, -7),
                List.of("spend_7d"),
                inputs -> {
                    // Read-to-write upgrade: refused with
                    // IllegalStateException, which computeDerived
                    // treats like any failing transformation.
                    self.get().ingest("user-42", "spend_7d", 999, T0);
                    return 1;
                }));
        store.ingest("user-42", "spend_7d", 21, T0);
        long auditBefore = store.lastAuditSequence();

        FeatureVector vector = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> store.vector("user-42", List.of("sneaky"), T0));
        assertEquals(-7.0, vector.get("sneaky"));
        assertTrue(vector.wasDefaulted("sneaky"));
        assertEquals(21.0, store.latest("user-42", "spend_7d").orElseThrow().value(),
                "the refused mutation must not have landed");
        assertEquals(auditBefore, store.lastAuditSequence());
    }
}
