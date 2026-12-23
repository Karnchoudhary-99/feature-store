package com.karn.featurestore;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal RFC 4180 CSV line parser: comma-separated fields, a field
 * may be double-quoted to carry commas, and {@code ""} inside a quoted
 * field is a literal quote. One record per line — quoted fields may
 * not span lines — so that a malformed row can be reported by line
 * number without losing the rest of the batch. No runtime
 * dependencies, like the rest of the store.
 */
final class CsvLine {

    private CsvLine() {
    }

    /**
     * Splits one CSV line into fields. Unquoted fields are trimmed;
     * quoted fields keep their content exactly.
     *
     * @throws IllegalArgumentException on an unterminated quoted field
     *                                  or stray characters after one
     */
    static List<String> parse(String line) {
        List<String> fields = new ArrayList<>();
        int i = 0;
        int n = line.length();
        while (true) {
            StringBuilder field = new StringBuilder();
            // Skip spaces before deciding whether the field is quoted,
            // so `a, "b,c"` reads the same as `a,"b,c"`.
            int probe = i;
            while (probe < n && line.charAt(probe) == ' ') {
                probe++;
            }
            if (probe < n && line.charAt(probe) == '"') {
                i = probe + 1;
                boolean closed = false;
                while (i < n) {
                    char c = line.charAt(i);
                    if (c == '"') {
                        if (i + 1 < n && line.charAt(i + 1) == '"') {
                            field.append('"');
                            i += 2;
                        } else {
                            closed = true;
                            i++;
                            break;
                        }
                    } else {
                        field.append(c);
                        i++;
                    }
                }
                if (!closed) {
                    throw new IllegalArgumentException("unterminated quoted CSV field");
                }
                while (i < n && line.charAt(i) == ' ') {
                    i++;
                }
                if (i < n && line.charAt(i) != ',') {
                    throw new IllegalArgumentException(
                            "unexpected character '" + line.charAt(i) + "' after quoted CSV field");
                }
            } else {
                while (i < n && line.charAt(i) != ',') {
                    field.append(line.charAt(i));
                    i++;
                }
                fields.add(field.toString().strip());
                if (i >= n) {
                    return fields;
                }
                i++; // consume the comma
                if (i > n) {
                    return fields;
                }
                if (i == n) {
                    fields.add("");
                    return fields;
                }
                continue;
            }
            fields.add(field.toString());
            if (i >= n) {
                return fields;
            }
            i++; // consume the comma
            if (i == n) {
                fields.add("");
                return fields;
            }
        }
    }
}
