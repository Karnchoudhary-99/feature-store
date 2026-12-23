package com.karn.featurestore;

import java.util.Objects;
import java.util.StringJoiner;

/**
 * Renders a {@link TrainingSet} as CSV or JSONL for a training job.
 *
 * <p>Both formats carry the same columns in the same order —
 * {@code entity_id}, {@code event_time} (ISO-8601), {@code label}, one
 * column per feature in view order, and {@code defaulted_features}
 * naming the entries that are declared defaults rather than real
 * observations (empty when the row was fully observed). Keeping the
 * defaulted marker in the export, instead of dropping it at the file
 * boundary, is what lets a training job filter or weight rows that
 * were mostly substitutes.
 */
public final class TrainingSetExport {

    private TrainingSetExport() {
    }

    /** CSV with a header row; fields are quoted only when they need it. */
    public static String toCsv(TrainingSet set) {
        Objects.requireNonNull(set, "set");
        StringBuilder out = new StringBuilder();
        StringJoiner header = new StringJoiner(",");
        header.add("entity_id").add("event_time").add("label");
        set.featureNames().forEach(header::add);
        header.add("defaulted_features");
        out.append(header).append('\n');
        for (TrainingRow row : set.rows()) {
            StringJoiner line = new StringJoiner(",");
            line.add(csvField(row.entityId()));
            line.add(csvField(row.eventTime().toString()));
            line.add(csvField(text(row.label())));
            for (String feature : set.featureNames()) {
                line.add(csvField(text(row.features().get(feature))));
            }
            line.add(csvField(String.join(";", set.featureNames().stream()
                    .filter(row.features()::wasDefaulted).toList())));
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /** One JSON object per line, values natively typed. */
    public static String toJsonl(TrainingSet set) {
        Objects.requireNonNull(set, "set");
        StringBuilder out = new StringBuilder();
        for (TrainingRow row : set.rows()) {
            StringJoiner fields = new StringJoiner(",");
            fields.add(jsonField("entity_id", row.entityId()));
            fields.add(jsonField("event_time", row.eventTime().toString()));
            fields.add(jsonField("label", row.label()));
            for (String feature : set.featureNames()) {
                fields.add(jsonField(feature, row.features().get(feature)));
            }
            StringJoiner defaulted = new StringJoiner(",");
            for (String feature : set.featureNames()) {
                if (row.features().wasDefaulted(feature)) {
                    defaulted.add(jsonString(feature));
                }
            }
            fields.add("\"defaulted_features\":[" + defaulted + "]");
            out.append('{').append(fields).append('}').append('\n');
        }
        return out.toString();
    }

    /** Integral numbers render without a trailing {@code .0}. */
    private static String text(Object value) {
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return Long.toString((long) d);
            }
            return Double.toString(d);
        }
        return String.valueOf(value);
    }

    private static String csvField(String field) {
        if (field.contains(",") || field.contains("\"")
                || field.contains("\n") || field.contains("\r")) {
            return '"' + field.replace("\"", "\"\"") + '"';
        }
        return field;
    }

    private static String jsonField(String name, Object value) {
        String rendered = value instanceof Number || value instanceof Boolean
                ? text(value)
                : jsonString(String.valueOf(value));
        return jsonString(name) + ":" + rendered;
    }

    private static String jsonString(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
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
}
