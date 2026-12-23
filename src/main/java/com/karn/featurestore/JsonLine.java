package com.karn.featurestore;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal parser for one flat JSON object per line (JSONL batch
 * rows): string keys; string, number, boolean, or null values.
 * Nested objects/arrays are rejected — a feature row is flat by
 * definition, and saying so beats silently misreading one. Numbers
 * come back as {@link Double}; strings support the standard JSON
 * escapes including {@code \\uXXXX}. Duplicate keys are rejected so a
 * row can never carry two values for the same field. No runtime
 * dependencies, like the rest of the store.
 */
final class JsonLine {

    private final String text;
    private int pos;

    private JsonLine(String text) {
        this.text = text;
    }

    static Map<String, Object> parseObject(String line) {
        JsonLine parser = new JsonLine(line);
        Map<String, Object> object = parser.object();
        parser.skipWhitespace();
        if (parser.pos != parser.text.length()) {
            throw parser.error("trailing characters after JSON object");
        }
        return object;
    }

    private Map<String, Object> object() {
        skipWhitespace();
        expect('{', "a JSON object");
        Map<String, Object> map = new LinkedHashMap<>();
        skipWhitespace();
        if (peek('}')) {
            pos++;
            return map;
        }
        while (true) {
            skipWhitespace();
            if (!peek('"')) {
                throw error("expected a string key");
            }
            String key = string();
            skipWhitespace();
            expect(':', "':' after key '" + key + "'");
            Object value = value();
            if (map.containsKey(key)) {
                throw error("duplicate key '" + key + "'");
            }
            map.put(key, value);
            skipWhitespace();
            if (peek(',')) {
                pos++;
                continue;
            }
            if (peek('}')) {
                pos++;
                return map;
            }
            throw error("expected ',' or '}'");
        }
    }

    private Object value() {
        skipWhitespace();
        if (pos >= text.length()) {
            throw error("expected a value");
        }
        char c = text.charAt(pos);
        return switch (c) {
            case '"' -> string();
            case '{', '[' -> throw error("nested JSON values are not supported in a feature row");
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> number();
        };
    }

    private Object literal(String word, Object value) {
        if (!text.startsWith(word, pos)) {
            throw error("invalid literal, expected " + word);
        }
        pos += word.length();
        return value;
    }

    private Double number() {
        int start = pos;
        if (peek('-')) {
            pos++;
        }
        while (pos < text.length() && "0123456789.eE+-".indexOf(text.charAt(pos)) >= 0) {
            pos++;
        }
        if (start == pos) {
            throw error("expected a value");
        }
        String token = text.substring(start, pos);
        try {
            double parsed = Double.parseDouble(token);
            if (!Double.isFinite(parsed)) {
                throw error("number must be finite, got '" + token + "'");
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw error("invalid number '" + token + "'");
        }
    }

    private String string() {
        expect('"', "a string");
        StringBuilder out = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') {
                return out.toString();
            }
            if (c == '\\') {
                if (pos >= text.length()) {
                    break;
                }
                char esc = text.charAt(pos++);
                switch (esc) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (pos + 4 > text.length()) {
                            throw error("truncated \\u escape");
                        }
                        String hex = text.substring(pos, pos + 4);
                        try {
                            out.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException e) {
                            throw error("invalid \\u escape '" + hex + "'");
                        }
                        pos += 4;
                    }
                    default -> throw error("invalid escape '\\" + esc + "'");
                }
            } else if (c < 0x20) {
                throw error("unescaped control character in string");
            } else {
                out.append(c);
            }
        }
        throw error("unterminated string");
    }

    private boolean peek(char c) {
        return pos < text.length() && text.charAt(pos) == c;
    }

    private void expect(char c, String what) {
        if (!peek(c)) {
            throw error("expected " + what);
        }
        pos++;
    }

    private void skipWhitespace() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                pos++;
            } else {
                return;
            }
        }
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException(message + " (at column " + (pos + 1) + ")");
    }
}
