package com.karn.featurestore;

import java.util.Map;
import java.util.StringJoiner;

/**
 * Minimal JSON writer for HTTP responses: strings with full escaping,
 * numbers, booleans, null, and flat objects built from already-rendered
 * field values. The read side already exists ({@link JsonLine}); this
 * is its write-side twin, so the HTTP API needs no runtime dependency
 * either. Integral numbers render without a trailing {@code .0},
 * matching the training-set export.
 */
final class Json {

    private Json() {
    }

    /** Renders a scalar feature value (string / number / boolean / null). */
    static String value(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("cannot render non-finite number " + d);
            }
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return Long.toString((long) d);
            }
            return Double.toString(d);
        }
        if (value instanceof Boolean) {
            return value.toString();
        }
        return string(String.valueOf(value));
    }

    /** Renders a JSON string literal, escaping everything JSON requires. */
    static String string(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    /** {@code "name":rendered} — the rendered part is already JSON. */
    static String field(String name, String rendered) {
        return string(name) + ":" + rendered;
    }

    /** Joins already-rendered fields into one JSON object, order kept. */
    static String object(String... fields) {
        return "{" + String.join(",", fields) + "}";
    }

    /** Joins already-rendered items into one JSON array, order kept. */
    static String array(Iterable<String> renderedItems) {
        StringJoiner joiner = new StringJoiner(",", "[", "]");
        renderedItems.forEach(joiner::add);
        return joiner.toString();
    }

    /** An array of JSON strings. */
    static String stringArray(Iterable<String> values) {
        StringJoiner joiner = new StringJoiner(",", "[", "]");
        for (String value : values) {
            joiner.add(string(value));
        }
        return joiner.toString();
    }

    /** An object whose values are scalars, in the map's iteration order. */
    static String scalarObject(Map<String, Object> values) {
        StringJoiner joiner = new StringJoiner(",", "{", "}");
        values.forEach((name, value) -> joiner.add(field(name, value(value))));
        return joiner.toString();
    }

    /** The one error shape every HTTP failure uses: {@code {"error":"…"}}. */
    static String error(String message) {
        return object(field("error", string(message)));
    }
}
