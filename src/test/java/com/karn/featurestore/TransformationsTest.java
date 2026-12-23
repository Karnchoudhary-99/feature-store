package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TransformationsTest {

    @Test
    void arithmeticTransformationsComputeFromNamedInputs() {
        Map<String, Object> inputs = Map.of("spend", 120.0, "txns", 12.0, "refunds", 20.0);
        assertEquals(10.0, Transformations.ratio("spend", "txns").apply(inputs));
        assertEquals(100.0, Transformations.difference("spend", "refunds").apply(inputs));
        assertEquals(152.0,
                Transformations.sum(List.of("spend", "txns", "refunds")).apply(inputs));
        assertEquals(1440.0,
                Transformations.product(List.of("spend", "txns")).apply(inputs));
    }

    @Test
    void ratioByZeroIsUnavailableNotInfinity() {
        assertThrows(IllegalArgumentException.class, () ->
                Transformations.ratio("spend", "txns")
                        .apply(Map.of("spend", 10.0, "txns", 0.0)));
    }

    @Test
    void nonNumericOrUnlistedInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () ->
                Transformations.ratio("plan", "txns")
                        .apply(Map.of("plan", "pro", "txns", 2.0)));
        // A factory name that was not declared as an input resolves to
        // no value; that must fail loudly inside the transformation
        // (the store then defaults the derived feature), never read
        // as zero.
        assertThrows(IllegalArgumentException.class, () ->
                Transformations.sum(List.of("spend", "missing"))
                        .apply(Map.of("spend", 1.0)));
        assertThrows(IllegalArgumentException.class, () ->
                Transformations.sum(List.of()));
    }

    @Test
    void log1pCompressesAndRejectsNegatives() {
        assertEquals(0.0, Transformations.log1p("txns").apply(Map.of("txns", 0.0)));
        assertEquals(Math.log1p(99.0),
                Transformations.log1p("txns").apply(Map.of("txns", 99.0)));
        assertThrows(IllegalArgumentException.class, () ->
                Transformations.log1p("txns").apply(Map.of("txns", -1.0)));
    }

    @Test
    void clampWinsorizesAndValidatesBounds() {
        Transformation clamp = Transformations.clamp("spend", 0, 1000);
        assertEquals(0.0, clamp.apply(Map.of("spend", -5.0)));
        assertEquals(500.0, clamp.apply(Map.of("spend", 500.0)));
        assertEquals(1000.0, clamp.apply(Map.of("spend", 5000.0)));
        assertThrows(IllegalArgumentException.class,
                () -> Transformations.clamp("spend", 10, 1));
        assertThrows(IllegalArgumentException.class,
                () -> Transformations.clamp("spend", 0, Double.POSITIVE_INFINITY));
    }

    @Test
    void isAtLeastCountsTheThresholdItself() {
        Transformation highValue = Transformations.isAtLeast("avg_txn", 50);
        assertEquals(true, highValue.apply(Map.of("avg_txn", 50.0)));
        assertEquals(false, highValue.apply(Map.of("avg_txn", 49.99)));
        assertThrows(IllegalArgumentException.class,
                () -> Transformations.isAtLeast("avg_txn", Double.NaN));
    }

    @Test
    void mapCategoryMapsFallsBackOrRefuses() {
        Map<String, String> tiers = Map.of("free", "basic", "pro", "premium");
        Transformation withFallback =
                Transformations.mapCategory("plan", tiers, "basic");
        assertEquals("premium", withFallback.apply(Map.of("plan", "pro")));
        assertEquals("basic", withFallback.apply(Map.of("plan", "enterprise")));

        Transformation strict = Transformations.mapCategory("plan", tiers, null);
        assertThrows(IllegalArgumentException.class,
                () -> strict.apply(Map.of("plan", "enterprise")));
        assertThrows(IllegalArgumentException.class,
                () -> strict.apply(Map.of("plan", 3.0)));
        assertThrows(IllegalArgumentException.class,
                () -> Transformations.mapCategory("plan", Map.of(), "basic"));
    }

    @Test
    void derivedFeatureValidatesItsInputs() {
        FeatureDef def = new FeatureDef("avg_txn", FeatureType.NUMERIC, 0);
        Transformation ratio = Transformations.ratio("spend", "txns");
        assertThrows(IllegalArgumentException.class,
                () -> new DerivedFeature(def, List.of(), ratio));
        assertThrows(IllegalArgumentException.class,
                () -> new DerivedFeature(def, List.of("avg_txn"), ratio));
        assertThrows(IllegalArgumentException.class,
                () -> new DerivedFeature(def, List.of("spend", "spend"), ratio));
        assertThrows(IllegalArgumentException.class,
                () -> new DerivedFeature(def, List.of(" "), ratio));

        DerivedFeature derived = new DerivedFeature(def, List.of("spend", "txns"), ratio);
        assertEquals("avg_txn", derived.name());
        assertThrows(UnsupportedOperationException.class,
                () -> derived.inputs().add("refunds"));
    }
}
