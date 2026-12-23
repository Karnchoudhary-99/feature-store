package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class FeatureDefTest {

    @Test
    void numericDefaultNormalizesToDouble() {
        FeatureDef def = new FeatureDef("age_years", FeatureType.NUMERIC, 30);
        assertEquals(30.0, def.defaultValue());
    }

    @Test
    void rejectsBadNames() {
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("Age", FeatureType.NUMERIC, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("9lives", FeatureType.NUMERIC, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("has-dash", FeatureType.NUMERIC, 0));
    }

    @Test
    void rejectsDefaultOfWrongType() {
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("age_years", FeatureType.NUMERIC, "thirty"));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("plan", FeatureType.CATEGORICAL, 7));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("is_active", FeatureType.BOOLEAN, "yes"));
    }

    @Test
    void rejectsNonFiniteAndBlankDefaults() {
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("score", FeatureType.NUMERIC, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("plan", FeatureType.CATEGORICAL, "  "));
    }

    @Test
    void rejectsNonPositiveTtl() {
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("score", FeatureType.NUMERIC, 0, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureDef("score", FeatureType.NUMERIC, 0, Duration.ofDays(-1)));
    }
}
