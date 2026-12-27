package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CorrelationReportTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.register(new FeatureDef("session_minutes", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
        // spend tracks txn perfectly; session_minutes is unrelated
        // noise against both.
        double[][] rows = {
                {1, 10, 30}, {2, 20, 5}, {3, 30, 25}, {4, 40, 10}, {5, 50, 20}};
        for (int i = 0; i < rows.length; i++) {
            String entity = "u" + (i + 1);
            store.ingest(entity, "txn_count_7d", rows[i][0], day(1));
            store.ingest(entity, "spend_7d", rows[i][1], day(1));
            store.ingest(entity, "session_minutes", rows[i][2], day(1));
            store.ingest(entity, "plan", "pro", day(1));
        }
    }

    private static Instant day(long days) {
        return T0.plus(Duration.ofDays(days));
    }

    @Test
    void wholeStorePairsNumericAndNamesSkipped() {
        CorrelationReport report = store.correlations(day(2));

        assertEquals("", report.viewId());
        assertEquals(List.of("txn_count_7d", "spend_7d", "session_minutes"),
                report.featureNames());
        assertEquals(List.of("plan", "is_active"), report.skippedFeatures());
        assertEquals(5, report.entities());
        assertEquals(3, report.pairs().size());
        // Strongest first: the perfect pair leads.
        FeatureCorrelation strongest = report.strongest().orElseThrow();
        assertEquals("txn_count_7d", strongest.featureA());
        assertEquals("spend_7d", strongest.featureB());
        assertEquals(1.0, strongest.pearson(), 1e-12);
        assertEquals(strongest, report.pairs().get(0));
        assertEquals(List.of(strongest), report.redundantPairs(0.9));
        assertTrue(report.undefinedPairs().isEmpty());
    }

    @Test
    void pairLookupWorksInEitherOrder() {
        CorrelationReport report = store.correlations(day(2));

        assertEquals(report.pair("txn_count_7d", "spend_7d"),
                report.pair("spend_7d", "txn_count_7d"));
        assertTrue(report.pair("txn_count_7d", "plan").isEmpty());
    }

    @Test
    void listScopeKeepsGivenOrderAndSkipsNonNumeric() {
        CorrelationReport report = store.correlations(
                List.of("spend_7d", "plan", "txn_count_7d"), day(2));

        assertEquals(List.of("spend_7d", "txn_count_7d"),
                report.featureNames());
        assertEquals(List.of("plan"), report.skippedFeatures());
        assertEquals(1, report.pairs().size());
        assertEquals("spend_7d", report.pairs().get(0).featureA());
    }

    @Test
    void viewAndPinnedScopesNameTheView() {
        store.registerView(new FeatureView("churn", 1,
                List.of("plan", "txn_count_7d", "spend_7d")));
        store.registerView(new FeatureView("churn", 2,
                List.of("plan", "txn_count_7d")));

        CorrelationReport pinned = store.correlations("churn", 1, day(2));
        assertEquals("churn@v1", pinned.viewId());
        assertEquals(1, pinned.pairs().size());
        assertEquals(List.of("plan"), pinned.skippedFeatures());

        CorrelationReport latest = store.correlations(
                store.view("churn").orElseThrow(), day(2));
        assertEquals("churn@v2", latest.viewId());
        // One numeric feature: no pairs, and that is stated by an
        // empty list plus the skipped names — not an error.
        assertTrue(latest.pairs().isEmpty());
        assertTrue(latest.strongest().isEmpty());

        assertThrows(IllegalArgumentException.class,
                () -> store.correlations("churn", 99, day(2)));
        assertThrows(IllegalArgumentException.class,
                () -> store.correlations("nope", 1, day(2)));
    }

    @Test
    void undefinedPairsSortLastAndAreNamed() {
        store.register(new FeatureDef("rare_score", FeatureType.NUMERIC, 0,
                Duration.ofDays(30)));
        store.ingest("u1", "rare_score", 7, day(1));
        store.ingest("u2", "rare_score", 8, day(1));

        CorrelationReport report = store.correlations(day(2));

        assertEquals(6, report.pairs().size());
        List<FeatureCorrelation> undefined = report.undefinedPairs();
        assertEquals(3, undefined.size());
        assertTrue(undefined.stream().allMatch(pair ->
                pair.status()
                        == FeatureCorrelation.Status.INSUFFICIENT_DATA));
        // Every defined pair precedes every undefined one.
        assertEquals(undefined,
                report.pairs().subList(3, report.pairs().size()));
    }

    @Test
    void duplicateAndUnknownScopeFeaturesAreRefused() {
        assertThrows(IllegalArgumentException.class, () ->
                store.correlations(
                        List.of("spend_7d", "spend_7d"), day(2)));
        assertThrows(IllegalArgumentException.class, () ->
                store.correlations(List.of("spend_7d", "nope"), day(2)));
        assertThrows(IllegalArgumentException.class, () ->
                store.correlations(List.of(), day(2)));
    }

    @Test
    void derivedFeaturesCorrelateThroughTheirInputs() {
        store.registerDerived(new DerivedFeature(
                new FeatureDef("double_spend", FeatureType.NUMERIC, 0),
                List.of("spend_7d"),
                inputs -> ((Number) inputs.get("spend_7d")).doubleValue() * 2));

        FeatureCorrelation result =
                store.correlation("spend_7d", "double_spend", day(2));
        assertEquals(1.0, result.pearson(), 1e-12);
        assertTrue(result.derivedB());
        assertEquals(5, result.pairedEntities());

        // Age the inputs out: the derived side goes stale with them,
        // so nobody pairs — the derived value is never computed
        // from a substitute for the coefficient either.
        FeatureCorrelation aged =
                store.correlation("spend_7d", "double_spend", day(40));
        assertEquals(0, aged.pairedEntities());
        assertEquals(FeatureCorrelation.Status.INSUFFICIENT_DATA,
                aged.status());
    }

    @Test
    void reportRejectsPairsOutsideScope() {
        FeatureCorrelation pair = store.correlation(
                "txn_count_7d", "spend_7d", day(2));
        assertThrows(IllegalArgumentException.class, () ->
                new CorrelationReport(day(2), "",
                        List.of("txn_count_7d"), List.of(), 5,
                        List.of(pair)));
        assertThrows(IllegalArgumentException.class, () ->
                new CorrelationReport(day(3), "",
                        List.of("txn_count_7d", "spend_7d"), List.of(), 5,
                        List.of(pair)));
    }
}
