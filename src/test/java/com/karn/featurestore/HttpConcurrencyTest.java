package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * The HTTP layer under concurrent load: the server's thread pool
 * dispatches in parallel, GET routes take the store's read lock and
 * POST routes the write lock, so parallel ingestion loses nothing
 * and parallel serving always answers from one consistent instant.
 */
class HttpConcurrencyTest {

    @Test
    void parallelHttpIngestAndServeStayConsistent() throws Exception {
        try (HttpTestSupport http = new HttpTestSupport()) {
            int writers = 4;
            int perWriter = 50;
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int w = 0; w < writers; w++) {
                int writer = w;
                tasks.add(() -> {
                    for (int i = 0; i < perWriter; i++) {
                        FeatureStoreHttpServer.Response created = http.post("/ingest",
                                "{\"entity_id\":\"http-" + writer + "-" + i
                                        + "\",\"feature\":\"txn_count_7d\",\"value\":" + i
                                        + ",\"event_time\":\"2026-12-03T00:00:00Z\"}");
                        assertEquals(201, created.status(), created.json());
                    }
                    return null;
                });
            }
            for (int r = 0; r < 4; r++) {
                tasks.add(() -> {
                    for (int i = 0; i < 100; i++) {
                        FeatureStoreHttpServer.Response served = http.get(
                                "/entities/user-42/views/churn?version=2"
                                        + "&at=2026-12-12T00:00:00Z");
                        assertEquals(200, served.status(), served.json());
                        assertTrue(served.json().contains("\"plan\":\"pro\""),
                                served.json());
                        FeatureStoreHttpServer.Response health = http.get("/health");
                        assertEquals(200, health.status(), health.json());
                    }
                    return null;
                });
            }

            ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
            try {
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Void>> futures = new ArrayList<>();
                for (Callable<Void> task : tasks) {
                    futures.add(pool.submit(() -> {
                        start.await();
                        return task.call();
                    }));
                }
                start.countDown();
                for (Future<Void> future : futures) {
                    future.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            // Seeded user-42 plus every HTTP-ingested entity, and the
            // audit trail counted each HTTP ingest exactly once (the
            // single-row route rides the batch path, one summary
            // event per request).
            assertEquals(1 + writers * perWriter, http.store.entityIds().size());
            assertEquals(writers * perWriter,
                    http.store.auditLog(AuditAction.BATCH_INGESTED).size());
            FeatureStoreHttpServer.Response served = http.get(
                    "/entities/http-3-49/features?names=txn_count_7d"
                            + "&at=2026-12-04T00:00:00Z");
            assertTrue(served.json().contains("\"txn_count_7d\":49"), served.json());
        }
    }
}
