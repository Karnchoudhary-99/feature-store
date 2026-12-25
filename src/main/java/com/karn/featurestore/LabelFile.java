package com.karn.featurestore;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Reads a labels file for a training-set export: one labelled
 * observation per row — {@code entity_id}, {@code event_time} (the
 * leakage boundary, ISO-8601 or epoch seconds) and {@code label}.
 *
 * <p>Unlike batch ingestion, where good rows land and bad rows are
 * reported, a labels file is read <b>all or nothing</b>: exporting
 * the good rows and dropping the bad ones would silently change the
 * label distribution the model trains on. Every bad row is collected
 * and reported with its line number in one error, so the file can be
 * fixed in one pass and re-run whole.
 *
 * <p>CSV needs a header naming exactly {@code entity_id,event_time,label}
 * (any order). JSONL rows are flat objects with exactly those keys;
 * {@code event_time} may be an ISO string or epoch seconds (string or
 * number). Blank lines are skipped in both.
 *
 * <p>Label typing: {@link LabelType#AUTO} reads JSONL labels natively
 * and CSV labels as boolean ({@code true}/{@code false}), then finite
 * number, then string. That guess is wrong for a string label that
 * looks numeric ({@code "007"} the category, not 7 the number), so a
 * caller who knows the type can pin it with {@code NUMERIC},
 * {@code BOOLEAN} or {@code STRING} and every row is checked against
 * it instead of guessed. A blank label is always an error — a missing
 * label is not an empty-string class.
 */
final class LabelFile {

    /** How label values are read; see the class docs. */
    enum LabelType {
        AUTO, NUMERIC, BOOLEAN, STRING;

        static LabelType parse(String raw) {
            return switch (raw.toLowerCase(java.util.Locale.ROOT)) {
                case "auto" -> AUTO;
                case "numeric" -> NUMERIC;
                case "boolean" -> BOOLEAN;
                case "string" -> STRING;
                default -> throw new IllegalArgumentException(
                        "unknown label type '" + raw
                                + "' (expected auto, numeric, boolean or string)");
            };
        }
    }

    private static final List<String> COLUMNS = List.of("entity_id", "event_time", "label");

    private LabelFile() {
    }

    static List<LabelledExample> parseCsv(String csv, LabelType labelType) {
        Objects.requireNonNull(csv, "csv");
        Objects.requireNonNull(labelType, "labelType");
        String[] lines = csv.split("\\r\\n|\\r|\\n", -1);
        Map<String, Integer> columns = null;
        List<LabelledExample> examples = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            if (raw.isBlank()) {
                continue;
            }
            if (columns == null) {
                columns = csvHeader(raw);
                continue;
            }
            try {
                List<String> fields = CsvLine.parse(raw);
                if (fields.size() != columns.size()) {
                    throw new IllegalArgumentException(
                            "expected " + columns.size() + " fields, got " + fields.size());
                }
                examples.add(example(
                        fields.get(columns.get("entity_id")),
                        fields.get(columns.get("event_time")),
                        csvLabel(fields.get(columns.get("label")), labelType)));
            } catch (IllegalArgumentException e) {
                errors.add("line " + (i + 1) + ": " + e.getMessage());
            }
        }
        if (columns == null) {
            throw new IllegalArgumentException(
                    "labels CSV has no header row (expected entity_id,event_time,label)");
        }
        return finish(examples, errors);
    }

    static List<LabelledExample> parseJsonl(String jsonl, LabelType labelType) {
        Objects.requireNonNull(jsonl, "jsonl");
        Objects.requireNonNull(labelType, "labelType");
        String[] lines = jsonl.split("\\r\\n|\\r|\\n", -1);
        List<LabelledExample> examples = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            if (raw.isBlank()) {
                continue;
            }
            try {
                Map<String, Object> row = JsonLine.parseObject(raw);
                for (String key : row.keySet()) {
                    if (!COLUMNS.contains(key)) {
                        throw new IllegalArgumentException(
                                "unknown key '" + key
                                        + "' (expected entity_id,event_time,label)");
                    }
                }
                for (String key : COLUMNS) {
                    if (!row.containsKey(key)) {
                        throw new IllegalArgumentException("missing key '" + key + "'");
                    }
                }
                Object entity = row.get("entity_id");
                if (!(entity instanceof String entityId)) {
                    throw new IllegalArgumentException(
                            "'entity_id' must be a string, got " + describe(entity));
                }
                examples.add(example(
                        entityId,
                        row.get("event_time"),
                        jsonLabel(row.get("label"), labelType)));
            } catch (IllegalArgumentException e) {
                errors.add("line " + (i + 1) + ": " + e.getMessage());
            }
        }
        return finish(examples, errors);
    }

    /** All or nothing: any bad row refuses the whole file, naming every one. */
    private static List<LabelledExample> finish(
            List<LabelledExample> examples, List<String> errors) {
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(
                    "labels file has " + errors.size() + " bad row"
                            + (errors.size() == 1 ? "" : "s")
                            + " (nothing exported): " + String.join("; ", errors));
        }
        return List.copyOf(examples);
    }

    private static LabelledExample example(String entityId, Object rawEventTime, Object label) {
        return new LabelledExample(entityId.strip(), eventTime(rawEventTime), label);
    }

    private static Instant eventTime(Object raw) {
        if (raw instanceof Number number) {
            double seconds = number.doubleValue();
            if (seconds != Math.rint(seconds)) {
                throw new IllegalArgumentException(
                        "event_time epoch seconds must be a whole number, got " + raw);
            }
            return Instant.ofEpochSecond(number.longValue());
        }
        if (raw instanceof String s) {
            String text = s.strip();
            try {
                return Instant.parse(text);
            } catch (DateTimeParseException notIso) {
                try {
                    return Instant.ofEpochSecond(Long.parseLong(text));
                } catch (NumberFormatException notEpoch) {
                    throw new IllegalArgumentException(
                            "event_time must be an ISO-8601 instant or epoch seconds, got '"
                                    + s + "'");
                }
            }
        }
        throw new IllegalArgumentException(
                "event_time must be an ISO-8601 instant or epoch seconds, got "
                        + describe(raw));
    }

    private static Object csvLabel(String raw, LabelType labelType) {
        String text = raw.strip();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("label must not be blank");
        }
        return switch (labelType) {
            case STRING -> raw;
            case BOOLEAN -> booleanLabel(text);
            case NUMERIC -> numericLabel(text);
            case AUTO -> {
                if (text.equals("true") || text.equals("false")) {
                    yield Boolean.parseBoolean(text);
                }
                try {
                    double number = Double.parseDouble(text);
                    if (Double.isFinite(number)) {
                        yield number;
                    }
                } catch (NumberFormatException notNumeric) {
                    // Falls through to the string label below.
                }
                yield raw;
            }
        };
    }

    private static Object jsonLabel(Object raw, LabelType labelType) {
        if (raw == null) {
            throw new IllegalArgumentException("label must not be null");
        }
        return switch (labelType) {
            case AUTO -> {
                if (raw instanceof String s && s.isBlank()) {
                    throw new IllegalArgumentException("label must not be blank");
                }
                yield raw;
            }
            case STRING -> {
                if (!(raw instanceof String s) || s.isBlank()) {
                    throw new IllegalArgumentException(
                            "label must be a non-blank string, got " + describe(raw));
                }
                yield s;
            }
            case BOOLEAN -> raw instanceof Boolean bool
                    ? bool
                    : raw instanceof String s
                            ? booleanLabel(s.strip())
                            : fail("label must be true or false, got " + describe(raw));
            case NUMERIC -> raw instanceof Number number
                    ? finite(number)
                    : raw instanceof String s
                            ? numericLabel(s.strip())
                            : fail("label must be a number, got " + describe(raw));
        };
    }

    private static Object fail(String message) {
        throw new IllegalArgumentException(message);
    }

    private static Boolean booleanLabel(String text) {
        if (text.equals("true")) {
            return Boolean.TRUE;
        }
        if (text.equals("false")) {
            return Boolean.FALSE;
        }
        throw new IllegalArgumentException(
                "label must be true or false, got '" + text + "'");
    }

    private static Double numericLabel(String text) {
        try {
            return finite(Double.parseDouble(text));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "label must be a number, got '" + text + "'");
        }
    }

    private static Double finite(Number number) {
        double value = number.doubleValue();
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("label must be finite, got " + number);
        }
        return value;
    }

    private static String describe(Object value) {
        return value == null
                ? "null"
                : value.getClass().getSimpleName() + " (" + value + ")";
    }

    private static Map<String, Integer> csvHeader(String raw) {
        List<String> names = CsvLine.parse(raw);
        Map<String, Integer> columns = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i).strip();
            if (!Set.copyOf(COLUMNS).contains(name)) {
                throw new IllegalArgumentException(
                        "unknown labels CSV column '" + name
                                + "' (expected entity_id,event_time,label)");
            }
            if (columns.putIfAbsent(name, i) != null) {
                throw new IllegalArgumentException(
                        "duplicate labels CSV column '" + name + "'");
            }
        }
        if (columns.size() != COLUMNS.size()) {
            throw new IllegalArgumentException(
                    "labels CSV header must name entity_id,event_time,label; got " + names);
        }
        return columns;
    }
}
