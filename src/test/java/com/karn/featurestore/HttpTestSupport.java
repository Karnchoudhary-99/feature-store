package com.karn.featurestore;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Shared fixture for the HTTP API tests: a seeded store behind the
 * server's routing layer. Requests go through
 * {@link FeatureStoreHttpServer#dispatch} — the exact code the socket
 * adapter calls — so the suite needs no bound port; the demo and CI
 * exercise the real socket.
 */
final class HttpTestSupport implements AutoCloseable {

    static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");

    final FeatureStore store = new FeatureStore();
    final FeatureStoreHttpServer server;

    HttpTestSupport() throws IOException {
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "is_active")));
        store.registerView(new FeatureView("churn", 2,
                List.of("plan", "is_active", "txn_count_7d")));
        store.ingest("user-42", "plan", "pro", DEC1.plus(Duration.ofDays(10)));
        store.ingest("user-42", "txn_count_7d", 12, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "spend_7d", 120, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "is_active", true, DEC1.plus(Duration.ofDays(2)));
        server = new FeatureStoreHttpServer(store, 0);
    }

    FeatureStoreHttpServer.Response get(String path) {
        return request("GET", path, "");
    }

    FeatureStoreHttpServer.Response post(String path, String body) {
        return request("POST", path, body);
    }

    private FeatureStoreHttpServer.Response request(String method, String path, String body) {
        int q = path.indexOf('?');
        String rawPath = q < 0 ? path : path.substring(0, q);
        String rawQuery = q < 0 ? null : path.substring(q + 1);
        return server.dispatch(method, rawPath, rawQuery, body);
    }

    @Override
    public void close() {
        server.close();
    }
}
