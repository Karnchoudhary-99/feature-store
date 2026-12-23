package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrainingSetTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("txn_count_7d", FeatureType.NUMERIC, 0, Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
        store.ingest("user-42", "plan", "free", DEC1);
        store.ingest("user-42", "txn_count_7d", 12, DEC1.plus(Duration.ofDays(2)));
        store.ingest("user-42", "is_active", true, DEC1.plus(Duration.ofDays(2)));
        // The future: plan upgrades on Dec 11. A label observed Dec 5
        // must never see it, however late the export runs.
        store.ingest("user-42", "plan", "pro", DEC1.plus(Duration.ofDays(10)));
        store.registerView(new FeatureView("churn", 1, List.of("plan", "is_active")));
        store.registerView(new FeatureView("churn", 2, List.of("plan", "is_active", "txn_count_7d")));
        return store;
    }

    @Test
    void labelJoinsFeaturesAsOfLabelTimeNeverFuture() {
        TrainingSet set = store().trainingSet("churn", 2, List.of(
                new LabelledExample("user-42", DEC1.plus(Duration.ofDays(4)), true)));
        assertEquals("churn@v2", set.viewId());
        assertEquals(List.of("plan", "is_active", "txn_count_7d"), set.featureNames());
        TrainingRow row = set.rows().get(0);
        assertEquals("free", row.features().get("plan")); // not "pro" from Dec 11
        assertEquals(true, row.features().get("is_active"));
        assertEquals(12.0, row.features().get("txn_count_7d"));
        assertTrue(row.features().defaulted().isEmpty());
        assertEquals(true, row.label());
    }

    @Test
    void staleAndUnknownEntitiesDefaultAndAreNamed() {
        TrainingSet set = store().trainingSet("churn", 2, List.of(
                // Dec 20: txn_count_7d is 18 days old, past its 7-day TTL.
                new LabelledExample("user-42", DEC1.plus(Duration.ofDays(19)), false),
                new LabelledExample("never-seen", DEC1.plus(Duration.ofDays(4)), false)));
        TrainingRow stale = set.rows().get(0);
        assertEquals("pro", stale.features().get("plan"));
        assertEquals(0.0, stale.features().get("txn_count_7d"));
        assertEquals(java.util.Set.of("txn_count_7d"), stale.features().defaulted());
        TrainingRow unknown = set.rows().get(1);
        assertEquals(3, unknown.features().defaulted().size());
        assertEquals(0, set.fullyObservedRows());
        assertEquals(2, set.defaultedCounts().get("txn_count_7d"));
        assertEquals(1, set.defaultedCounts().get("plan"));
        assertEquals(1.0, set.defaultRate("txn_count_7d"));
        assertEquals(0.5, set.defaultRate("plan"));
    }

    @Test
    void rowsKeepExampleOrderAndRepeatEntities() {
        Instant later = DEC1.plus(Duration.ofDays(12));
        Instant earlier = DEC1.plus(Duration.ofDays(4));
        TrainingSet set = store().trainingSet(List.of("plan"), List.of(
                new LabelledExample("user-42", later, "churned"),
                new LabelledExample("user-42", earlier, "kept")));
        assertEquals("", set.viewId());
        assertEquals("pro", set.rows().get(0).features().get("plan"));
        assertEquals("free", set.rows().get(1).features().get("plan"));
        assertEquals(List.of("churned", "kept"),
                set.rows().stream().map(TrainingRow::label).toList());
    }

    @Test
    void pinnedVersionTrainsOnThatVersionOnly() {
        TrainingSet set = store().trainingSet("churn", 1, List.of(
                new LabelledExample("user-42", DEC1.plus(Duration.ofDays(4)), 1)));
        assertEquals(List.of("plan", "is_active"), set.featureNames());
        assertThrows(IllegalArgumentException.class, () -> store().trainingSet("churn", 9,
                List.of(new LabelledExample("user-42", DEC1, 1))));
        assertThrows(IllegalArgumentException.class, () -> store().trainingSet("nope", 1,
                List.of(new LabelledExample("user-42", DEC1, 1))));
    }

    @Test
    void invalidFeatureListsAndLabelsAreRejected() {
        FeatureStore store = store();
        LabelledExample example = new LabelledExample("user-42", DEC1, 1);
        assertThrows(IllegalArgumentException.class,
                () -> store.trainingSet(List.of(), List.of(example)));
        assertThrows(IllegalArgumentException.class,
                () -> store.trainingSet(List.of("plan", "plan"), List.of(example)));
        assertThrows(IllegalArgumentException.class,
                () -> store.trainingSet(List.of("nope"), List.of(example)));
        assertThrows(IllegalArgumentException.class,
                () -> new LabelledExample(" ", DEC1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new LabelledExample("user-42", DEC1, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> new LabelledExample("user-42", DEC1, List.of(1)));
        assertThrows(NullPointerException.class,
                () -> new LabelledExample("user-42", DEC1, null));
    }

    @Test
    void emptyExampleListBuildsEmptySetWithFeatureContract() {
        TrainingSet set = store().trainingSet("churn", 1, List.of());
        assertTrue(set.isEmpty());
        assertEquals(List.of("plan", "is_active"), set.featureNames());
        assertEquals(0.0, set.defaultRate("plan"));
        assertThrows(IllegalArgumentException.class, () -> set.defaultRate("nope"));
    }
}
