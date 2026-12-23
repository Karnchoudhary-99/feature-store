package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FeatureViewTest {

    @Test
    void viewValidatesNameVersionAndFeatures() {
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureView("Churn", 1, List.of("plan")));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureView("churn", 0, List.of("plan")));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureView("churn", 1, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureView("churn", 1, List.of("plan", "plan")));
        assertThrows(IllegalArgumentException.class,
                () -> new FeatureView("churn", 1, List.of("Plan")));
        FeatureView view = new FeatureView("churn", 2, List.of("plan", "is_active"), "  churn model  ");
        assertEquals("churn@v2", view.id());
        assertEquals("churn model", view.description());
        assertTrue(view.contains("plan"));
        assertFalse(view.contains("txn_count_7d"));
        assertEquals(2, view.size());
    }

    @Test
    void viewFeatureListIsImmutableCopy() {
        List<String> features = new ArrayList<>(List.of("plan"));
        FeatureView view = new FeatureView("churn", 1, features);
        features.add("is_active");
        assertEquals(List.of("plan"), view.features());
        assertThrows(UnsupportedOperationException.class, () -> view.features().add("x"));
        assertEquals("", new FeatureView("churn", 1, List.of("plan"), null).description());
    }

    @Test
    void pureAppendIsNotBreaking() {
        FeatureView v1 = new FeatureView("churn", 1, List.of("plan", "is_active"));
        FeatureView v2 = new FeatureView("churn", 2, List.of("plan", "is_active", "txn_count_7d"));
        FeatureViewDiff diff = v1.diffTo(v2);
        assertEquals("churn@v1", diff.fromId());
        assertEquals("churn@v2", diff.toId());
        assertEquals(List.of("txn_count_7d"), diff.added());
        assertEquals(List.of(), diff.removed());
        assertEquals(List.of("plan", "is_active"), diff.kept());
        assertFalse(diff.reordered());
        assertFalse(diff.breaking(), "old list survives as a prefix: positional readers are safe");
        assertFalse(diff.identical());
    }

    @Test
    void insertRemoveAndReorderAreBreaking() {
        FeatureView v1 = new FeatureView("churn", 1, List.of("plan", "is_active"));

        FeatureView inserted = new FeatureView("churn", 2, List.of("plan", "txn_count_7d", "is_active"));
        assertTrue(v1.diffTo(inserted).breaking(), "a mid-list insert shifts positional slots");
        assertFalse(v1.diffTo(inserted).reordered());

        FeatureView removed = new FeatureView("churn", 2, List.of("plan"));
        FeatureViewDiff removal = v1.diffTo(removed);
        assertEquals(List.of("is_active"), removal.removed());
        assertTrue(removal.breaking());

        FeatureView reordered = new FeatureView("churn", 2, List.of("is_active", "plan"));
        FeatureViewDiff reorder = v1.diffTo(reordered);
        assertTrue(reorder.reordered());
        assertEquals(List.of("is_active", "plan"), reorder.kept());
        assertTrue(reorder.breaking());
    }

    @Test
    void identicalVersionsDiffCleanAndDifferentNamesRefuse() {
        FeatureView v1 = new FeatureView("churn", 1, List.of("plan"));
        FeatureView v2 = new FeatureView("churn", 2, List.of("plan"));
        assertTrue(v1.diffTo(v2).identical());
        assertFalse(v1.diffTo(v2).breaking());
        assertThrows(IllegalArgumentException.class,
                () -> v1.diffTo(new FeatureView("fraud", 1, List.of("plan"))));
    }
}
