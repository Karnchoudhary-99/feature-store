package com.karn.featurestore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {

    @Test
    void rendersScalarsWithNativeTypes() {
        assertEquals("12", Json.value(12.0));
        assertEquals("12.5", Json.value(12.5));
        assertEquals("-3", Json.value(-3));
        assertEquals("true", Json.value(true));
        assertEquals("null", Json.value(null));
        assertEquals("\"pro\"", Json.value("pro"));
    }

    @Test
    void escapesStringsFully() {
        assertEquals("\"a\\\"b\\\\c\\nd\\te\"", Json.string("a\"b\\c\nd\te"));
        assertEquals("\"\\u0001\"", Json.string(""));
        // Non-ASCII text passes through unescaped (UTF-8 on the wire).
        assertEquals("\"café\"", Json.string("café"));
    }

    @Test
    void buildsObjectsAndArraysInOrder() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("plan", "pro");
        values.put("txn_count_7d", 12.0);
        values.put("is_active", true);
        assertEquals(
                "{\"plan\":\"pro\",\"txn_count_7d\":12,\"is_active\":true}",
                Json.scalarObject(values));
        assertEquals("[\"a\",\"b\"]", Json.stringArray(List.of("a", "b")));
        assertEquals("[]", Json.stringArray(List.of()));
        assertEquals("{\"error\":\"nope\"}", Json.error("nope"));
    }

    @Test
    void refusesNonFiniteNumbers() {
        assertThrows(IllegalArgumentException.class, () -> Json.value(Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> Json.value(Double.POSITIVE_INFINITY));
    }
}
