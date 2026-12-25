package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConstraintSnapshotTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store() {
        FeatureStore store = new FeatureStore();
        store.register(new FeatureDef("score", FeatureType.NUMERIC, 0,
                ValueConstraints.range(0.0, 1.0)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free",
                ValueConstraints.allowed("free", "pro", "team")));
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0));
        store.registerDerived(new DerivedFeature(
                new FeatureDef("spend_capped", FeatureType.NUMERIC, 0,
                        ValueConstraints.atMost(10_000)),
                List.of("spend_7d"),
                inputs -> inputs.get("spend_7d")));
        store.ingest("u1", "score", 0.5, T0);
        store.ingest("u1", "plan", "pro", T0);
        return store;
    }

    @Test
    void constraintsRoundTripThroughSnapshot() {
        FeatureStore store = store();
        String snapshot = StoreSnapshot.capture(store);
        assertTrue(snapshot.contains("\"min\":0"), snapshot);
        assertTrue(snapshot.contains("\"max\":1"), snapshot);
        assertTrue(snapshot.contains("\"allowed\":\"free\\npro\\nteam\""), snapshot);
        // Unconstrained features keep their exact old shape.
        assertTrue(snapshot.contains(
                "{\"kind\":\"feature\",\"name\":\"spend_7d\",\"type\":\"NUMERIC\","
                        + "\"default\":0,\"ttl\":null}"), snapshot);

        FeatureStore restored = StoreSnapshot.restore(snapshot,
                Map.of("spend_capped", inputs -> inputs.get("spend_7d")));
        assertEquals(ValueConstraints.range(0.0, 1.0),
                restored.definition("score").orElseThrow().constraints());
        assertEquals(ValueConstraints.allowed("free", "pro", "team"),
                restored.definition("plan").orElseThrow().constraints());
        assertEquals(ValueConstraints.atMost(10_000),
                restored.definition("spend_capped").orElseThrow().constraints());
        assertTrue(restored.definition("spend_7d").orElseThrow().constraints().isEmpty());
        // Byte-identical re-capture, and the restored store still
        // rejects out-of-domain writes.
        assertEquals(snapshot, StoreSnapshot.capture(restored));
        assertThrows(IllegalArgumentException.class,
                () -> restored.ingest("u2", "score", 2, T0));
        assertThrows(IllegalArgumentException.class,
                () -> restored.ingest("u2", "plan", "enterprise", T0));
    }

    @Test
    void preConstraintSnapshotLoadsUnchanged() {
        String old = """
                {"kind":"header","format":"feature-store-snapshot","version":1}
                {"kind":"feature","name":"plan","type":"CATEGORICAL","default":"free","ttl":null}
                {"kind":"value","entity_id":"u1","feature":"plan","value":"enterprise","event_time":"2026-12-01T00:00:00Z"}
                {"kind":"end","features":1,"derived":0,"views":0,"values":1,"entities":1}
                """;
        FeatureStore restored = StoreSnapshot.restore(old);
        assertTrue(restored.definition("plan").orElseThrow().constraints().isEmpty());
        assertEquals("enterprise",
                restored.vector("u1", List.of("plan"), T0).values().get("plan"));
    }

    @Test
    void corruptConstraintFieldsAreRejectedWithLineNumbers() {
        String header = "{\"kind\":\"header\",\"format\":\"feature-store-snapshot\","
                + "\"version\":1}\n";
        String end = "{\"kind\":\"end\",\"features\":1,\"derived\":0,\"views\":0,"
                + "\"values\":0,\"entities\":0}\n";
        // min above max
        assertCorrupt(header
                + "{\"kind\":\"feature\",\"name\":\"score\",\"type\":\"NUMERIC\","
                + "\"default\":0,\"ttl\":null,\"min\":2,\"max\":1}\n" + end);
        // range on a categorical feature
        assertCorrupt(header
                + "{\"kind\":\"feature\",\"name\":\"plan\",\"type\":\"CATEGORICAL\","
                + "\"default\":\"free\",\"ttl\":null,\"min\":0}\n" + end);
        // default outside its own domain
        assertCorrupt(header
                + "{\"kind\":\"feature\",\"name\":\"score\",\"type\":\"NUMERIC\","
                + "\"default\":5,\"ttl\":null,\"max\":1}\n" + end);
        // non-numeric bound
        assertCorrupt(header
                + "{\"kind\":\"feature\",\"name\":\"score\",\"type\":\"NUMERIC\","
                + "\"default\":0,\"ttl\":null,\"min\":\"low\"}\n" + end);
        // empty allowed set
        assertCorrupt(header
                + "{\"kind\":\"feature\",\"name\":\"plan\",\"type\":\"CATEGORICAL\","
                + "\"default\":\"free\",\"ttl\":null,\"allowed\":\"\"}\n" + end);
        // unknown extra field still refused
        assertCorrupt(header
                + "{\"kind\":\"feature\",\"name\":\"score\",\"type\":\"NUMERIC\","
                + "\"default\":0,\"ttl\":null,\"bogus\":1}\n" + end);
        // a stored value outside the declared domain refuses the restore
        assertCorrupt(header
                + "{\"kind\":\"feature\",\"name\":\"score\",\"type\":\"NUMERIC\","
                + "\"default\":0,\"ttl\":null,\"max\":1}\n"
                + "{\"kind\":\"value\",\"entity_id\":\"u1\",\"feature\":\"score\","
                + "\"value\":9,\"event_time\":\"2026-12-01T00:00:00Z\"}\n"
                + "{\"kind\":\"end\",\"features\":1,\"derived\":0,\"views\":0,"
                + "\"values\":1,\"entities\":1}\n");
    }

    private void assertCorrupt(String snapshot) {
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> StoreSnapshot.restore(snapshot));
        assertFalse(e.getMessage().isBlank());
    }
}
