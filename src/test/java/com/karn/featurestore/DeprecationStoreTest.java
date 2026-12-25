package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Recording and lifting deprecations: the registry checks a bare
 * record cannot (the feature and its replacement must exist, the
 * replacement must be active, a second deprecation must not
 * silently rewrite the first reason).
 */
class DeprecationStoreTest {

    private static final Instant AT = Instant.parse("2026-12-25T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("txn_count_28d", FeatureType.NUMERIC, 0));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
    }

    @Test
    void deprecateRecordsAndReports() {
        FeatureDeprecation recorded = store.deprecate(
                "txn_count_7d", "superseded by the 28-day window", "txn_count_28d", AT);
        assertTrue(store.isDeprecated("txn_count_7d"));
        assertFalse(store.isDeprecated("txn_count_28d"));
        assertEquals(recorded, store.deprecation("txn_count_7d").orElseThrow());
        assertEquals(List.of(recorded), store.deprecatedFeatures());
        assertEquals(List.of("txn_count_28d", "plan"), store.activeFeatureNames());
        // The definition stays registered: pinned consumers keep it.
        assertEquals(
                List.of("txn_count_7d", "txn_count_28d", "plan"), store.featureNames());
    }

    @Test
    void deprecatingAnUnknownFeatureIsAnError() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.deprecate("nope", "why", null, AT));
        assertTrue(e.getMessage().contains("unknown feature 'nope'"));
    }

    @Test
    void deprecatingTwiceDoesNotRewriteTheFirstReason() {
        store.deprecate("plan", "first reason", null, AT);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> store.deprecate("plan", "second reason", null, AT));
        assertTrue(e.getMessage().contains("already deprecated"));
        assertTrue(e.getMessage().contains("first reason"));
        assertEquals("first reason", store.deprecation("plan").orElseThrow().reason());
    }

    @Test
    void replacementMustBeRegistered() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.deprecate("txn_count_7d", "why", "txn_count_90d", AT));
        assertTrue(e.getMessage().contains("is not registered"));
        assertFalse(store.isDeprecated("txn_count_7d"));
    }

    @Test
    void replacementMustStillBeActive() {
        store.deprecate("txn_count_28d", "also going away", null, AT);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> store.deprecate("txn_count_7d", "why", "txn_count_28d", AT));
        assertTrue(e.getMessage().contains("itself deprecated"));
        assertFalse(store.isDeprecated("txn_count_7d"));
    }

    @Test
    void reactivateLiftsTheDeprecation() {
        store.deprecate("plan", "mistake", null, AT);
        FeatureDeprecation lifted = store.reactivate("plan");
        assertEquals("mistake", lifted.reason());
        assertFalse(store.isDeprecated("plan"));
        assertTrue(store.deprecatedFeatures().isEmpty());
        assertEquals(store.featureNames(), store.activeFeatureNames());
        // And it can be deprecated again, with a fresh reason.
        store.deprecate("plan", "for real this time", null, AT);
        assertEquals(
                "for real this time", store.deprecation("plan").orElseThrow().reason());
    }

    @Test
    void reactivatingAnActiveOrUnknownFeatureIsAnError() {
        assertThrows(IllegalStateException.class, () -> store.reactivate("plan"));
        assertThrows(IllegalArgumentException.class, () -> store.reactivate("nope"));
    }

    @Test
    void deprecatedFeaturesKeepDeprecationOrder() {
        store.deprecate("plan", "why", null, AT);
        store.deprecate("txn_count_7d", "why", "txn_count_28d", AT);
        assertEquals(
                List.of("plan", "txn_count_7d"),
                store.deprecatedFeatures().stream()
                        .map(FeatureDeprecation::feature).toList());
    }
}
