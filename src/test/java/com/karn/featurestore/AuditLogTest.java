package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Registry, view and lifecycle mutations land in the audit log, in order. */
class AuditLogTest {

    private static final Instant AT = Instant.parse("2026-12-26T00:00:00Z");

    private FeatureStore storeWithFeatures() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef(
                "txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        return store;
    }

    @Test
    void aNewStoreHasAnEmptyLog() {
        FeatureStore store = new FeatureStore();
        assertEquals(List.of(), store.auditLog());
        assertEquals(0, store.lastAuditSequence());
        assertEquals(List.of(), store.auditSince(0));
    }

    @Test
    void registrationIsRecordedWithTheDefinition() {
        FeatureStore store = storeWithFeatures();
        List<AuditEvent> log = store.auditLog();
        assertEquals(2, log.size());
        assertEquals(1, log.get(0).sequence());
        assertEquals(AuditAction.FEATURE_REGISTERED, log.get(0).action());
        assertEquals("txn_count_7d", log.get(0).subject());
        assertTrue(log.get(0).detail().contains("type=NUMERIC"));
        assertTrue(log.get(0).detail().contains("ttl=PT168H"));
        assertEquals(2, log.get(1).sequence());
        assertTrue(log.get(1).detail().contains("ttl=none"));
        assertEquals(2, store.lastAuditSequence());
    }

    @Test
    void aDeclaredDomainIsPartOfTheRegistrationDetail() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("score", FeatureType.NUMERIC, 0,
                ValueConstraints.range(0.0, 1.0)));
        assertTrue(store.auditLog().get(0).detail().contains("domain=[0.0, 1.0]"));
    }

    @Test
    void derivedRegistrationNamesItsInputs() {
        FeatureStore store = storeWithFeatures();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("avg_txn_value", FeatureType.NUMERIC, 0),
                List.of("spend_7d", "txn_count_7d"),
                Transformations.ratio("spend_7d", "txn_count_7d")));
        AuditEvent event = store.auditLog().get(3);
        assertEquals(AuditAction.DERIVED_FEATURE_REGISTERED, event.action());
        assertEquals("avg_txn_value", event.subject());
        assertTrue(event.detail().contains("inputs=spend_7d,txn_count_7d"));
    }

    @Test
    void publishingAViewRecordsThePinnedIdAndFeatures() {
        FeatureStore store = storeWithFeatures();
        store.registerView(new FeatureView("churn", 1, List.of("plan", "txn_count_7d")));
        store.registerView(new FeatureView("churn", 2, List.of("plan")));
        List<AuditEvent> published = store.auditLog(AuditAction.VIEW_PUBLISHED);
        assertEquals(2, published.size());
        assertEquals("churn@v1", published.get(0).subject());
        assertEquals("features=plan,txn_count_7d", published.get(0).detail());
        assertEquals(List.of(published.get(1)), store.auditLogFor("churn@v2"));
    }

    @Test
    void deprecationAndReactivationAreBothRecorded() {
        FeatureStore store = storeWithFeatures();
        store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
        store.deprecate("txn_count_7d", "superseded by the 28-day window",
                "txn_count_28d", AT);
        store.reactivate("txn_count_7d");
        List<AuditEvent> log = store.auditLogFor("txn_count_7d");
        assertEquals(3, log.size());
        assertEquals(AuditAction.FEATURE_DEPRECATED, log.get(1).action());
        assertTrue(log.get(1).detail().contains("replacement=txn_count_28d"));
        assertTrue(log.get(1).detail().contains("superseded by the 28-day window"));
        assertEquals(AuditAction.FEATURE_REACTIVATED, log.get(2).action());
        assertTrue(log.get(2).detail().contains("lifted_deprecation_from=" + AT));
    }

    @Test
    void refusedMutationsRecordNothing() {
        FeatureStore store = storeWithFeatures();
        assertThrows(IllegalStateException.class, () -> store.register(
                new FeatureDef("plan", FeatureType.CATEGORICAL, "free")));
        assertThrows(IllegalArgumentException.class,
                () -> store.registerView(new FeatureView("churn", 1, List.of("nope"))));
        assertThrows(IllegalStateException.class, () -> store.reactivate("plan"));
        assertEquals(2, store.auditLog().size());
        assertEquals(2, store.lastAuditSequence());
    }

    @Test
    void readsRecordNothing() {
        FeatureStore store = storeWithFeatures();
        store.featureNames();
        store.vector("user-42", List.of("plan"), AT);
        store.freshness(AT);
        store.lineage("plan");
        assertEquals(2, store.auditLog().size());
    }

    @Test
    void auditSinceIsThePollingRead() {
        FeatureStore store = storeWithFeatures();
        store.registerView(new FeatureView("churn", 1, List.of("plan")));
        assertEquals(3, store.auditSince(0).size());
        assertEquals(List.of(store.auditLog().get(2)), store.auditSince(2));
        assertEquals(List.of(), store.auditSince(3));
        assertEquals(List.of(), store.auditSince(99));
        assertThrows(IllegalArgumentException.class, () -> store.auditSince(-1));
    }

    @Test
    void anUnknownSubjectIsEmptyNotAnError() {
        FeatureStore store = storeWithFeatures();
        assertEquals(List.of(), store.auditLogFor("never_existed"));
        assertEquals(List.of(), store.auditLog(AuditAction.ENTITY_ERASED));
    }

    @Test
    void theReturnedLogIsACopy() {
        FeatureStore store = storeWithFeatures();
        assertThrows(UnsupportedOperationException.class,
                () -> store.auditLog().add(store.auditLog().get(0)));
    }
}
