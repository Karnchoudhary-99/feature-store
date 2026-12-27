package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CohortJsonTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private FeatureStore store;

    @BeforeEach
    void setUp() {
        store = new FeatureStore();
        store.register(new FeatureDef("spend_7d", FeatureType.NUMERIC, 0,
                Duration.ofDays(7)));
        store.register(new FeatureDef("plan", FeatureType.CATEGORICAL, "free"));
        store.register(new FeatureDef("is_active", FeatureType.BOOLEAN, false));
        store.ingest("u1", "spend_7d", 50, T0);
        store.ingest("u1", "plan", "pro", T0);
        store.ingest("u2", "plan", "pro", T0);
    }

    @Test
    void renderCarriesPredicatesCountsAndMatchValues() {
        CohortSearchResult result = store.cohortSearch(List.of(
                CohortPredicate.gte("spend_7d", 30),
                CohortPredicate.eq("plan", "pro")), T0.plus(Duration.ofDays(1)));

        String json = CohortJson.render(result);

        assertTrue(json.contains("\"total_matches\":1"), json);
        assertTrue(json.contains("\"known_entities\":2"), json);
        assertTrue(json.contains("\"excluded_entities\":1"), json);
        assertTrue(json.contains("\"truncated\":false"), json);
        assertTrue(json.contains("\"limit\":null"), json);
        assertTrue(json.contains("\"entity_ids\":[\"u1\"]"), json);
        assertTrue(json.contains(
                "\"feature\":\"spend_7d\",\"operator\":\"gte\",\"value\":30"),
                json);
        assertTrue(json.contains("\"values\":{\"spend_7d\":50,\"plan\":\"pro\"}"),
                json);
    }

    @Test
    void whereParsesClausesAgainstRegisteredTypes() {
        List<CohortPredicate> predicates = CohortWhere.parse(
                "spend_7d:gte:30;plan:eq:pro;is_active:=:true", store);

        assertEquals(3, predicates.size());
        assertEquals(30.0, predicates.get(0).value());
        assertEquals("pro", predicates.get(1).value());
        assertEquals(Boolean.TRUE, predicates.get(2).value());
        assertEquals(CohortOperator.EQ, predicates.get(2).operator());
    }

    @Test
    void whereCategoricalValueMayContainColons() {
        List<CohortPredicate> predicates =
                CohortWhere.parse("plan:eq:pro:annual", store);

        assertEquals("pro:annual", predicates.get(0).value());
    }

    @Test
    void whereRefusesMalformedClauses() {
        assertThrows(IllegalArgumentException.class,
                () -> CohortWhere.parse("", store));
        assertThrows(IllegalArgumentException.class,
                () -> CohortWhere.parse("spend_7d:gte:30;", store));
        assertThrows(IllegalArgumentException.class,
                () -> CohortWhere.parse("spend_7d>=30", store));
        assertThrows(IllegalArgumentException.class,
                () -> CohortWhere.parse("nope:eq:1", store));
        assertThrows(IllegalArgumentException.class,
                () -> CohortWhere.parse("spend_7d:gte:lots", store));
        assertThrows(IllegalArgumentException.class,
                () -> CohortWhere.parse("is_active:eq:yes", store));
        assertThrows(IllegalArgumentException.class,
                () -> CohortWhere.parse("spend_7d:contains:3", store));
    }
}
